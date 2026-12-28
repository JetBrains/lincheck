// okhttp-jvm 5.5.1 — okhttp3.internal.dns.StateMachineDnsCall: the application-layer DNS call that runs one
// transport query per record type in parallel and serialises the application callback without a lock.
// "Application layer [Dns.Callback]s must be serialized. We don't want to use locks to guard access to
// [Dns.Callback] functions." (-StateMachineDnsCall.kt:39-40). A thread that is calling the callback holds a
// "lock" flag in the CAS-published state; other threads hand their records to it (lines 52-53, 237-328).
//
// Contract (Dns.kt): "Calls to [onRecords] and [onFailure] may be invoked by different threads, but never in
// parallel: a call will not be made until the prior call has returned." `last = true` and onFailure are
// "a terminal event and no further calls to this callback will be made for this call".
//
// The call queries AAAA and A (includeIPv6 = true, no HTTPS record: its handling shuffles randomly). setUp(), the
// initial part of every scenario, builds the call, its fixtures and its task runner and enqueues it; the operations
// complete the two transport queries from different threads, or cancel the call. Everything the test builds for the
// call is built inside the run (tool gap G1 in RESULT.md), so the scenarios are custom ones that start with setUp().
// The requested hostname is an IPv6 literal: Dns.Request and every Dns.Record.IpAddress canonicalise the hostname
// (Dns.kt:113-115, 164-166), and for a name it runs the IDNA mapping (a binary search over a large string table per
// character, -HostnamesCommon.kt:306-321), so slow under the checkers that the first scenario did not finish in 120 s
// (out/logs/idna-timeout/, thread dump at the end). An IPv6 literal takes the short path (lines 289-304); the call
// copies the hostname into the questions and records and never interprets it.
@file:OptIn(OkHttpInternalApi::class)

import java.io.IOException
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Dns
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.concurrent.TaskRunner
import okhttp3.internal.dns.DnsQuery
import okhttp3.internal.dns.Question
import okhttp3.internal.dns.StateMachineDnsCall
import okhttp3.internal.dns.TYPE_A
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Records the callback events and detects two callback methods running at the same time. */
class SerialCallbackRecorder : Dns.Callback {
    private val inside = AtomicInteger()
    val overlaps = AtomicInteger()
    val events = ConcurrentLinkedQueue<String>()

    override fun onRecords(call: Dns.Call, last: Boolean, records: List<Dns.Record>) {
        enter()
        for (r in records) events.add(if ((r as Dns.Record.IpAddress).address is Inet4Address) "record A" else "record AAAA")
        if (last) events.add("last")
        exit()
    }

    override fun onFailure(call: Dns.Call, e: IOException) {
        enter()
        events.add("failure")
        exit()
    }

    private fun enter() {
        if (inside.incrementAndGet() != 1) overlaps.incrementAndGet()
    }

    private fun exit() {
        inside.decrementAndGet()
    }
}

class StateMachineDnsCallTest {
    private var queryA: FakeTransportQuery? = null
    private var queryAAAA: FakeTransportQuery? = null
    private var answers: DnsAnswers? = null
    private var callback: SerialCallbackRecorder? = null
    private var call: StateMachineDnsCall? = null

    @Operation fun setUp() {
        answers = DnsAnswers()
        val cb = SerialCallbackRecorder()
        callback = cb
        call = StateMachineDnsCall(
            taskRunner = TaskRunner(RecordingBackend()),
            request = Dns.Request("fd00::1"),
            queryFactory = TestQueryFactory(this),
            includeIPv6 = true,
            includeServiceMetadata = false,
        ).also { it.enqueue(cb) }
    }

    /** A named class, not a lambda: the call keeps the factory. */
    private class TestQueryFactory(val test: StateMachineDnsCallTest) : DnsQuery.Factory {
        override fun newQuery(question: Question): DnsQuery =
            FakeTransportQuery(question).also { if (question.type == TYPE_A) test.queryA = it else test.queryAAAA = it }
    }

    // No results: cancel() cancels the queries one after the other (lines 148-161), so whether a racing answer
    // still counts is not atomic with respect to cancel; the validation function checks the callback contract.
    @Operation fun respondA() { queryA!!.respond(answers!!.responseA) }
    @Operation fun respondAAAA() { queryAAAA!!.respond(answers!!.responseAAAA) }
    @Operation fun failA() { queryA!!.fail() }
    @Operation fun failAAAA() { queryAAAA!!.fail() }
    @Operation fun cancel() = call!!.cancel()
    @Operation fun isCanceled(): Boolean = call!!.isCanceled()

    /** After all threads have finished: the callback contract of Dns.kt held. */
    @Validate fun callbackContract() {
        val callback = callback!!
        check(callback.overlaps.get() == 0) { "two callback methods ran at the same time" }
        val events = ArrayList(callback.events)
        var terminal = -1
        for (i in events.indices) if (events[i] == "last" || events[i] == "failure") { terminal = i; break }
        check(terminal == -1 || terminal == events.size - 1) { "events after the terminal event: $events" }
        val a = queryA!!
        val aaaa = queryAAAA!!
        if (a.isDone && aaaa.isDone) check(terminal != -1) { "both queries completed, no terminal event: $events" }
        if (terminal != -1) {
            check(a.isDone && aaaa.isDone) { "terminal event before both queries completed: $events" }
            val anyFailed = a.failed || aaaa.failed
            check((events[terminal] == "failure") == anyFailed) { "wrong terminal event: $events" }
        }
        var expectedA = 0
        var expectedAAAA = 0
        if (a.succeeded) expectedA = 1
        if (aaaa.succeeded) expectedAAAA = 1
        var seenA = 0
        var seenAAAA = 0
        for (e in events) {
            if (e == "record A") seenA++
            if (e == "record AAAA") seenAAAA++
        }
        check(seenA == expectedA && seenAAAA == expectedAAAA) { "records lost or duplicated: $events" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            // Both transport queries answer at the same time: one thread delivers, the other hands over.
            addCustomScenario {
                initial { actor(StateMachineDnsCallTest::setUp) }
                parallel {
                    thread { actor(StateMachineDnsCallTest::respondAAAA) }
                    thread { actor(StateMachineDnsCallTest::respondA) }
                }
                post { actor(StateMachineDnsCallTest::isCanceled) }
            }
            // One query answers while the other fails.
            addCustomScenario {
                initial { actor(StateMachineDnsCallTest::setUp) }
                parallel {
                    thread { actor(StateMachineDnsCallTest::respondA) }
                    thread { actor(StateMachineDnsCallTest::failAAAA) }
                }
            }
            // Both queries fail at the same time.
            addCustomScenario {
                initial { actor(StateMachineDnsCallTest::setUp) }
                parallel {
                    thread { actor(StateMachineDnsCallTest::failAAAA) }
                    thread { actor(StateMachineDnsCallTest::failA) }
                }
            }
            // Both transport queries answer while the call is being canceled.
            addCustomScenario {
                initial { actor(StateMachineDnsCallTest::setUp) }
                parallel {
                    thread { actor(StateMachineDnsCallTest::respondAAAA) }
                    thread { actor(StateMachineDnsCallTest::respondA) }
                    thread { actor(StateMachineDnsCallTest::cancel) }
                }
                post { actor(StateMachineDnsCallTest::isCanceled) }
            }
            // One query answers, the other fails, while the call is canceled.
            addCustomScenario {
                initial { actor(StateMachineDnsCallTest::setUp) }
                parallel {
                    thread { actor(StateMachineDnsCallTest::respondAAAA); actor(StateMachineDnsCallTest::isCanceled) }
                    thread { actor(StateMachineDnsCallTest::failA); actor(StateMachineDnsCallTest::cancel) }
                }
                post { actor(StateMachineDnsCallTest::isCanceled) }
            }
            // An answer after the first one was delivered, racing with cancel.
            addCustomScenario {
                initial { actor(StateMachineDnsCallTest::setUp); actor(StateMachineDnsCallTest::respondA) }
                parallel {
                    thread { actor(StateMachineDnsCallTest::respondAAAA) }
                    thread { actor(StateMachineDnsCallTest::cancel) }
                }
                post { actor(StateMachineDnsCallTest::isCanceled) }
            }
        }
    }

    @Test fun classic() {
        ThreadDumpWatchdog.start(105)
        Lincheck.runConcurrentTest(options(), this::class.java)
    }
    @Test fun sc() {
        ThreadDumpWatchdog.start(105)
        options().model(Model.SC).checkOrFail(this::class.java)
    }
    @Test fun jmm() {
        ThreadDumpWatchdog.start(105)
        options().model(Model.JMM).checkOrFail(this::class.java)
    }

    companion object {
        init { Shared.touch() }
    }
}

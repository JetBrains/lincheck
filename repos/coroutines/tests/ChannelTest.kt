// kotlinx.coroutines 1.11.0 — kotlinx.coroutines.channels.BufferedChannel, second pass with larger samples.
//  - Channel(UNLIMITED), non-suspending operations, checked for linearizability. A sender stores its element with
//    a lazySet and only then CASes the cell state ("following the safe publication pattern",
//    BufferedChannel.kt:414-419 and 2802-2804). Upstream's own Lincheck test treats exactly these operations of
//    an unlimited channel as linearizable (ChannelsLincheckTest.kt, UnlimitedChannelLincheckTest).
//  - Channel(RENDEZVOUS): the litmus blocks of ChannelRendezvousTest again, with up to 240 executions each
//    instead of 5 to 40 (that class spent its time budget on the start-up of the checker).
// Segment size is the default (32). The coroutines of the litmus blocks have no dispatcher: they run on the
// thread that starts or resumes them.
@file:OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.explore
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

/** See cancelledSendVsTryReceive in ChannelRendezvousTest.kt. */
private fun deepCancelledSendVsTryReceive(): () -> String = {
    val undelivered = AtomicInteger(0)
    val ch = Channel<Int>(Channel.RENDEZVOUS, onUndeliveredElement = { undelivered.incrementAndGet() })
    val job = Job()
    val got = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val failures = AtomicInteger(0)
    val body: suspend () -> Unit = { ch.send(7) }
    huntStart(body, HuntCompletion(job, coroutine)) // this thread: the sender is now suspended in the channel
    val canceller = kotlin.concurrent.thread {
        try {
            job.cancel(java.util.concurrent.CancellationException("cancelled by the litmus"))
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val receiver = kotlin.concurrent.thread {
        try {
            val r = ch.tryReceive()
            if (r.isSuccess) got.set(r.getOrThrow())
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    canceller.join()
    receiver.join()
    val outcome =
        "got=${got.get()} undelivered=${undelivered.get()} coroutine=${coroutine.get()} failures=${failures.get()}"
    if (outcome != "got=7 undelivered=0 coroutine=1 failures=0" &&
        outcome != "got=-1 undelivered=1 coroutine=2 failures=0"
    ) {
        throw IllegalStateException("forbidden outcome: $outcome")
    }
    outcome
}

/** See suspendedIteratorTrySendVsClose in ChannelRendezvousTest.kt. */
private fun deepSuspendedIteratorTrySendVsClose(): () -> String = {
    val ch = Channel<Int>(Channel.RENDEZVOUS)
    val received = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val sent = AtomicInteger(-1)
    val closed = AtomicInteger(-1)
    val failures = AtomicInteger(0)
    val body: suspend () -> Unit = {
        val iterator = ch.iterator()
        received.set(if (iterator.hasNext()) iterator.next() else -2)
    }
    huntStart(body, HuntCompletion(EmptyCoroutineContext, coroutine)) // this thread: suspended in hasNext()
    val sender = kotlin.concurrent.thread {
        try {
            val r = ch.trySend(7)
            sent.set(if (r.isSuccess) 1 else if (r.isClosed) 2 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val closer = kotlin.concurrent.thread {
        try {
            closed.set(if (ch.close()) 1 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    sender.join()
    closer.join()
    val outcome = "sent=${sent.get()} received=${received.get()} coroutine=${coroutine.get()} " +
        "closed=${closed.get()} failures=${failures.get()}"
    if (outcome != "sent=1 received=7 coroutine=1 closed=1 failures=0" &&
        outcome != "sent=2 received=-2 coroutine=1 closed=1 failures=0"
    ) {
        throw IllegalStateException("forbidden outcome: $outcome")
    }
    outcome
}

/** See rendezvousReceiveVsTrySend in ChannelRendezvousTest.kt. */
private fun deepReceiveVsTrySend(viaIterator: Boolean): () -> String = {
    val ch = Channel<Int>(Channel.RENDEZVOUS)
    val received = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val sent = AtomicInteger(-1)
    val failures = AtomicInteger(0)
    val receiver = kotlin.concurrent.thread {
        val viaReceive: suspend () -> Unit = { received.set(ch.receive()) }
        val viaHasNext: suspend () -> Unit = {
            val iterator = ch.iterator()
            if (iterator.hasNext()) received.set(iterator.next())
        }
        val body = if (viaIterator) viaHasNext else viaReceive
        try {
            huntStart(body, HuntCompletion(EmptyCoroutineContext, coroutine))
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val sender = kotlin.concurrent.thread {
        try {
            sent.set(if (ch.trySend(7).isSuccess) 1 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    receiver.join()
    sender.join()
    val outcome = "sent=${sent.get()} received=${received.get()} coroutine=${coroutine.get()} failures=${failures.get()}"
    if (outcome != "sent=1 received=7 coroutine=1 failures=0" && outcome != "sent=0 received=-1 coroutine=0 failures=0") {
        throw IllegalStateException("forbidden outcome: $outcome")
    }
    outcome
}

/** See rendezvousSendVsTryReceive in ChannelRendezvousTest.kt. */
private fun deepSendVsTryReceive(): () -> String = {
    val ch = Channel<Int>(Channel.RENDEZVOUS)
    val got = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val failures = AtomicInteger(0)
    val sender = kotlin.concurrent.thread {
        val body: suspend () -> Unit = { ch.send(7) }
        try {
            huntStart(body, HuntCompletion(EmptyCoroutineContext, coroutine))
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val receiver = kotlin.concurrent.thread {
        try {
            val r = ch.tryReceive()
            if (r.isSuccess) got.set(r.getOrThrow())
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    sender.join()
    receiver.join()
    val outcome = "got=${got.get()} coroutine=${coroutine.get()} failures=${failures.get()}"
    if (outcome != "got=7 coroutine=1 failures=0" && outcome != "got=-1 coroutine=0 failures=0") {
        throw IllegalStateException("forbidden outcome: $outcome")
    }
    outcome
}

/** The number of events of the longest execution, taken from the exploration statistics. */
private fun deepLongestExecution(stats: String): Double? =
    Regex("""Events in exec graph\s+\(max\)\s*=\s*([0-9.]+)""").find(stats)?.groupValues?.get(1)?.toDoubleOrNull()

/**
 * As huntLitmus (HuntSupport.kt), with 5, 15, 60, 240, ... executions while the time [budget] allows it,
 * but it stops for growing executions only when the longest one is 2.5 times the longest of the first step:
 * huntLitmus stopped a block of LockFreeLinkedListTest whose executions merely differ in length.
 */
private fun deepLitmus(name: String, model: Model, maxInvocations: Int, block: () -> String, budget: HuntBudget) {
    println("HUNT_LITMUS $name [$model] warm-up on real threads: ${block()}")
    var cap = minOf(5, maxInvocations)
    var firstLongest: Double? = null
    while (true) {
        val start = System.currentTimeMillis()
        val e = explore(model, invocations = cap, stopOnException = true, block = block)
        val millis = System.currentTimeMillis() - start
        val completed = e.values.size + e.exceptions.size
        println(
            "HUNT_LITMUS $name [$model] at most $cap executions: " +
                "exhausted=${e.exhausted} completed=$completed in $millis ms"
        )
        println("  outcomes=${e.values.groupingBy { it }.eachCount()}")
        if (e.exceptions.isNotEmpty()) println("  exceptions=${e.exceptions.map { it.toString() }}")
        println("  stats=${e.stats}")
        if (e.failure != null) println("  failure:\n${e.failure}")
        check(e.failure == null) { "$name [$model]: the checker reported a failure, see the log" }
        check(e.exceptions.isEmpty()) { "$name [$model]: ${e.exceptions.first()}" }
        val longest = deepLongestExecution(e.stats)
        val first = firstLongest ?: longest
        firstLongest = first
        val growing = longest != null && first != null && longest > 2.5 * first
        val stop = when {
            e.exhausted -> "exhausted"
            cap >= maxInvocations -> "not exhausted: stopped at the cap of $maxInvocations executions"
            longest == null -> "not exhausted: stopped, no statistics"
            growing -> "not exhausted: stopped because the executions keep growing (longest $first, then $longest events)"
            millis * 5 > budget.remaining() -> "not exhausted: stopped by the time budget"
            else -> null
        }
        if (stop != null) {
            println("HUNT_LITMUS $name [$model] => $stop")
            check(completed > 0) { "$name [$model]: no execution completed" }
            return
        }
        cap = minOf(if (cap < 15) 15 else cap * 4, maxInvocations)
    }
}

@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ChannelTest {
    private val c = Channel<Int>(Channel.UNLIMITED)

    @Operation
    fun trySend(@Param(name = "value") v: Int): String {
        val r = c.trySend(v)
        return if (r.isSuccess) "sent" else if (r.isClosed) "closed" else "full"
    }

    @Operation
    fun tryReceive(): Any? {
        val r = c.tryReceive()
        return if (r.isSuccess) r.getOrThrow() else if (r.isClosed) "closed" else null
    }

    @Operation
    fun close(): Boolean = c.close()

    @Operation
    fun cancel() {
        c.cancel()
    }

    @Operation
    fun isClosedForSend(): Boolean = c.isClosedForSend

    @Operation
    fun isClosedForReceive(): Boolean = c.isClosedForReceive

    @Operation
    fun isEmpty(): Boolean = c.isEmpty

    private fun options(invocations: Int): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = invocations
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // Two sends against two receives, the rest is received afterwards: no element lost or duplicated.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(ChannelTest::trySend, 1); actor(ChannelTest::trySend, 2) }
                        thread { actor(ChannelTest::tryReceive); actor(ChannelTest::tryReceive) }
                    }
                    post { actor(ChannelTest::tryReceive); actor(ChannelTest::tryReceive) }
                }
            }
        }
        // Two senders and a receiver.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(ChannelTest::trySend, 1) }
                        thread { actor(ChannelTest::trySend, 2) }
                        thread { actor(ChannelTest::tryReceive); actor(ChannelTest::tryReceive) }
                    }
                    post { actor(ChannelTest::tryReceive); actor(ChannelTest::tryReceive) }
                }
            }
        }
        // close() against a send and three receives.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ChannelTest::trySend, 1) }
                    parallel {
                        thread { actor(ChannelTest::trySend, 2); actor(ChannelTest::close) }
                        thread {
                            actor(ChannelTest::tryReceive)
                            actor(ChannelTest::tryReceive)
                            actor(ChannelTest::tryReceive)
                        }
                    }
                    post { actor(ChannelTest::isClosedForReceive) }
                }
            }
        }
        // cancel() removes the buffered elements while a receiver and a sender are at work.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ChannelTest::trySend, 1); actor(ChannelTest::trySend, 2) }
                    parallel {
                        thread { actor(ChannelTest::cancel) }
                        thread { actor(ChannelTest::tryReceive); actor(ChannelTest::isEmpty) }
                        thread { actor(ChannelTest::trySend, 3) }
                    }
                    post { actor(ChannelTest::tryReceive); actor(ChannelTest::isClosedForReceive) }
                }
            }
        }

    private fun warmUp() {
        val t = ChannelTest()
        println(
            "HUNT_WARMUP trySend=${t.trySend(1)} isEmpty=${t.isEmpty()} tryReceive=${t.tryReceive()} " +
                "tryReceive=${t.tryReceive()} close=${t.close()} trySend=${t.trySend(2)} " +
                "isClosedForSend=${t.isClosedForSend()} isClosedForReceive=${t.isClosedForReceive()} " +
                "cancel=${t.cancel()} tryReceive=${t.tryReceive()}"
        )
    }

    private fun checkAll(model: Model) {
        printCoroutinesJar()
        warmUp()
        // One execution first: it pays for the start-up of the checker, which otherwise looks like a slow first step.
        val startUp = deepReceiveVsTrySend(true)
        println("HUNT_INFO start-up block on real threads: ${startUp()}")
        val startUpBegin = System.currentTimeMillis()
        val startUpRun = explore(model, invocations = 1, stopOnException = true, block = startUp)
        println(
            "HUNT_INFO checker start-up: ${startUpRun.values.size} execution in " +
                "${System.currentTimeMillis() - startUpBegin} ms, failure=${startUpRun.failure != null}"
        )
        val budget = HuntBudget(135_000)
        val parts = HuntParts("ChannelTest.$model")
        parts.part("linearizability of the non-suspending operations of an unlimited channel") {
            huntLincheck("unlimited channel", 1000, budget.slice(55_000)) { invocations ->
                options(invocations).model(model).checkOrFail(this::class.java)
            }
        }
        parts.part("litmus: hasNext()/next() vs trySend") {
            deepLitmus("rendezvous hasNext()/next() vs trySend", model, 240, deepReceiveVsTrySend(true), budget.slice(15_000))
        }
        parts.part("litmus: cancelled send() vs tryReceive with onUndeliveredElement") {
            deepLitmus("cancelled send() vs tryReceive", model, 240, deepCancelledSendVsTryReceive(), budget.slice(22_000))
        }
        parts.part("litmus: suspended hasNext(), trySend vs close") {
            deepLitmus(
                "suspended hasNext(): trySend vs close", model, 240,
                deepSuspendedIteratorTrySendVsClose(), budget.slice(18_000)
            )
        }
        parts.part("litmus: send() vs tryReceive") {
            deepLitmus("rendezvous send() vs tryReceive", model, 240, deepSendVsTryReceive(), budget.slice(12_000))
        }
        parts.part("litmus: receive() vs trySend") {
            deepLitmus("rendezvous receive() vs trySend", model, 240, deepReceiveVsTrySend(false), budget.slice(12_000))
        }
        parts.finish()
    }

    /** The mature checker for the linearizability part; the litmus blocks only run on real threads here. */
    @Test fun classic() {
        printCoroutinesJar()
        warmUp()
        huntStress("rendezvous hasNext()/next() vs trySend", 2_000, deepReceiveVsTrySend(true))
        huntStress("cancelled send() vs tryReceive", 2_000, deepCancelledSendVsTryReceive())
        huntStress("suspended hasNext(): trySend vs close", 2_000, deepSuspendedIteratorTrySendVsClose())
        huntStress("rendezvous send() vs tryReceive", 2_000, deepSendVsTryReceive())
        huntStress("rendezvous receive() vs trySend", 2_000, deepReceiveVsTrySend(false))
        Lincheck.runConcurrentTest(options(1000), this::class.java)
    }

    @Test fun sc() = checkAll(Model.SC)

    @Test fun jmm() = checkAll(Model.JMM)
}

// kotlinx.coroutines 1.11.0 — kotlinx.coroutines.channels.BufferedChannel through Channel(RENDEZVOUS):
// suspended senders and receivers. The paths that matter under a relaxed memory model:
//  - the element is stored with a lazySet and read by the other side after a CAS of the cell state
//    (BufferedChannel.kt:414-419, 1127, 2802-2804);
//  - a suspended iterator keeps its continuation and the received element in plain fields that the sender
//    reads and writes (BufferedChannelIterator.receiveResult / continuation, BufferedChannel.kt:1578, 1589-1590,
//    tryResumeHasNext at 1686-1697; the continuation field is annotated @BenignDataRace);
//  - a cancelled sender's handler reads the element before it CASes the cell state
//    (ChannelSegment.onCancellation, BufferedChannel.kt:2831-2832).
//
// The coroutines of the litmus blocks have no dispatcher: they run on the thread that starts or resumes them.
// Segment size is the default (32). The first version of this class ran with one cell per segment and
// 3000 executions per block, and timed out in its first block (out/logs/ChannelRendezvousTest.*.run1-segment1.log).
@file:OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

/**
 * A sender is suspended in send(7) on a channel with an onUndeliveredElement callback; then its Job is cancelled
 * while another thread calls tryReceive(). "Resources are never lost" (Channel KDoc, "Undelivered elements"):
 * the element is either received (and the send completes) or handed to the callback exactly once (and the send
 * is cancelled).
 */
private fun cancelledSendVsTryReceive(): () -> String = {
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
            // An explicit cause: without one the Job creates a JobCancellationException, which resets its stack
            // trace through Throwable.setStackTrace (Exceptions.kt:40-52) - JDK internals this block does not need.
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

/**
 * A receiver is suspended in hasNext() of an iterator; then trySend(7) races with close().
 * Either the element is handed over (trySend succeeds, next() is 7), or the channel is closed first
 * (trySend reports "closed", hasNext() returns false). Both paths go through the plain fields of the iterator
 * (tryResumeHasNext / tryResumeHasNextOnClosedChannel, BufferedChannel.kt:1686-1720).
 */
private fun suspendedIteratorTrySendVsClose(): () -> String = {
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

/** A receiver is suspended in receive(); two threads call trySend: exactly one succeeds and is received. */
private fun suspendedReceiveVsTwoTrySends(): () -> String = {
    val ch = Channel<Int>(Channel.RENDEZVOUS)
    val received = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val sent1 = AtomicInteger(-1)
    val sent2 = AtomicInteger(-1)
    val failures = AtomicInteger(0)
    val body: suspend () -> Unit = { received.set(ch.receive()) }
    huntStart(body, HuntCompletion(EmptyCoroutineContext, coroutine)) // this thread: suspended in receive()
    val sender1 = kotlin.concurrent.thread {
        try {
            sent1.set(if (ch.trySend(7).isSuccess) 1 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val sender2 = kotlin.concurrent.thread {
        try {
            sent2.set(if (ch.trySend(8).isSuccess) 1 else 0)
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    sender1.join()
    sender2.join()
    val outcome = "sent=${sent1.get()}${sent2.get()} received=${received.get()} " +
        "coroutine=${coroutine.get()} failures=${failures.get()}"
    if (outcome != "sent=10 received=7 coroutine=1 failures=0" &&
        outcome != "sent=01 received=8 coroutine=1 failures=0"
    ) {
        throw IllegalStateException("forbidden outcome: $outcome")
    }
    outcome
}

/**
 * A receiver coroutine (receive(), or hasNext()/next() of an iterator) races with trySend(7).
 * Either trySend succeeds and the receiver gets 7, or trySend fails ("no waiting receiver") and the receiver
 * stays suspended.
 * The receiver and the sender can make each other retry: the receiver poisons the cell of a sender that has
 * taken it but not filled it yet (BufferedChannel.kt:1054-1061), and both move on to the next cell.
 * The exploration of this block did not finish in the first run, so it is only sampled here.
 */
private fun rendezvousReceiveVsTrySend(viaIterator: Boolean): () -> String = {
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

/**
 * A sender coroutine suspended in send(7) races with tryReceive().
 * Either tryReceive gets 7 and the send completes, or tryReceive fails and the sender stays suspended.
 * Only sampled, for the same reason as [rendezvousReceiveVsTrySend].
 */
private fun rendezvousSendVsTryReceive(): () -> String = {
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

/**
 * Linearizability of send / receive / tryReceive / close on a rendezvous channel — the operations upstream's
 * RendezvousChannelLincheckTest uses; trySend is left out there and here ("not linearizable as it can ... make
 * a rendezvous with tryReceive").
 */
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ChannelRendezvousTest {
    private val c = Channel<Int>(Channel.RENDEZVOUS)

    @Operation
    suspend fun send(@Param(name = "value") v: Int): String =
        try {
            c.send(v)
            "sent"
        } catch (e: ClosedSendChannelException) {
            "closed"
        }

    @Operation
    suspend fun receive(): Any =
        try {
            c.receive()
        } catch (e: ClosedReceiveChannelException) {
            "closed"
        }

    @Operation
    fun tryReceive(): Any? {
        val r = c.tryReceive()
        return if (r.isSuccess) r.getOrThrow() else if (r.isClosed) "closed" else null
    }

    @Operation
    fun close(): Boolean = c.close()

    // Custom scenarios only: a scenario with suspending operations has no initial and no post part.
    // A sender and a receiver can make each other retry (see rendezvousReceiveVsTrySend), so the event-structure
    // checker gets at most 40 executions per scenario; the classic checker gets 1000.
    private fun options(invocations: Int): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            addCustomScenario {
                parallel {
                    thread { actor(ChannelRendezvousTest::send, 1) }
                    thread { actor(ChannelRendezvousTest::receive) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ChannelRendezvousTest::send, 1); actor(ChannelRendezvousTest::send, 2) }
                    thread { actor(ChannelRendezvousTest::receive); actor(ChannelRendezvousTest::receive) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ChannelRendezvousTest::send, 1); actor(ChannelRendezvousTest::close) }
                    thread { actor(ChannelRendezvousTest::receive); actor(ChannelRendezvousTest::tryReceive) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ChannelRendezvousTest::send, 1) }
                    thread { actor(ChannelRendezvousTest::receive) }
                    thread { actor(ChannelRendezvousTest::close) }
                }
            }
        }
    }

    private fun warmUp() {
        val t = ChannelRendezvousTest()
        println("HUNT_WARMUP tryReceive=${t.tryReceive()} close=${t.close()} tryReceive=${t.tryReceive()}")
    }

    private fun checkAll(model: Model) {
        printCoroutinesJar()
        warmUp()
        val budget = HuntBudget(140_000)
        val parts = HuntParts("ChannelRendezvousTest.$model")
        parts.part("litmus: cancelled send() vs tryReceive with onUndeliveredElement") {
            huntLitmus(
                "cancelled send() vs tryReceive", model, 600,
                cancelledSendVsTryReceive(), budget.slice(25_000)
            )
        }
        parts.part("litmus: suspended hasNext(), trySend vs close") {
            huntLitmus(
                "suspended hasNext(): trySend vs close", model, 600,
                suspendedIteratorTrySendVsClose(), budget.slice(20_000)
            )
        }
        parts.part("litmus: suspended receive(), two trySend") {
            huntLitmus(
                "suspended receive(): two trySend", model, 600,
                suspendedReceiveVsTwoTrySends(), budget.slice(20_000)
            )
        }
        parts.part("litmus (sampled): hasNext()/next() vs trySend") {
            huntLitmus(
                "rendezvous hasNext()/next() vs trySend", model, 40,
                rendezvousReceiveVsTrySend(true), budget.slice(12_000)
            )
        }
        parts.part("litmus (sampled): receive() vs trySend") {
            huntLitmus(
                "rendezvous receive() vs trySend", model, 40,
                rendezvousReceiveVsTrySend(false), budget.slice(12_000)
            )
        }
        parts.part("litmus (sampled): send() vs tryReceive") {
            huntLitmus(
                "rendezvous send() vs tryReceive", model, 40,
                rendezvousSendVsTryReceive(), budget.slice(12_000)
            )
        }
        parts.part("linearizability of send, receive, tryReceive, close (sampled)") {
            huntLincheck("rendezvous send, receive, tryReceive, close", 40, budget.slice(60_000)) { invocations ->
                options(invocations).model(model).checkOrFail(this::class.java)
            }
        }
        parts.finish()
    }

    /** The mature checker for the linearizability part; the litmus blocks only run on real threads here. */
    @Test fun classic() {
        printCoroutinesJar()
        warmUp()
        huntStress("cancelled send() vs tryReceive", 2_000, cancelledSendVsTryReceive())
        huntStress("suspended hasNext(): trySend vs close", 2_000, suspendedIteratorTrySendVsClose())
        huntStress("suspended receive(): two trySend", 2_000, suspendedReceiveVsTwoTrySends())
        huntStress("rendezvous hasNext()/next() vs trySend", 2_000, rendezvousReceiveVsTrySend(true))
        huntStress("rendezvous receive() vs trySend", 2_000, rendezvousReceiveVsTrySend(false))
        huntStress("rendezvous send() vs tryReceive", 2_000, rendezvousSendVsTryReceive())
        Lincheck.runConcurrentTest(options(1000), this::class.java)
    }

    @Test fun sc() = checkAll(Model.SC)

    @Test fun jmm() = checkAll(Model.JMM)
}

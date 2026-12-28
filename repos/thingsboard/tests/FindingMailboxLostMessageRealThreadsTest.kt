// ThingsBoard master @03fddb46 — F1 on real threads, without Lincheck (verifier's test).
// TbActorMailbox.enqueue checks destroyInProgress (TbActorMailbox.java:96) and adds the message afterwards (line 100);
// if destroy (line 229) and its drain task (lines 232-241) run in between, the message lands in a queue nobody reads:
// ready is false, so tryProcessQueue schedules nothing (line 121). The message is neither processed nor handed to
// onTbActorStopped.
//
// Each trial is a fresh, initialised mailbox. Thread "sender" tells message 2 (TbActorRef.tell); the test thread plays
// DefaultTbActorSystem.stop (destroy(null), lines 198-201) and the dispatcher thread that runs the drain task: it starts
// when the sender announces its tell. No library code is changed and nothing pauses a thread on purpose: whatever
// delays the sender between line 96 and the node link in ConcurrentLinkedQueue.offer comes from the machine and the
// JVM. The message is created before the trial, so the queue node is the sender's only allocation before the
// link.
package org.thingsboard.server.actors

import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FindingMailboxLostMessageRealThreadsTest {
    private class Trial {
        val delivery = Delivery()
        val executor = ManualExecutor()
        val mailbox = newMailbox(delivery, executor).also { it.initActor(); executor.runAll() }
        val msg = TestMsg(2, delivery)
        @Volatile var telling = false
    }

    @Volatile private var trial: Trial? = null
    @Volatile private var stop = false
    private val round = AtomicInteger()
    private val done = AtomicInteger()

    @Test fun realThreads() {
        val sender = Thread {
            var r = 0
            while (true) {
                r++
                var n = 0
                while (round.get() < r && !stop) {
                    if (++n > 1000) Thread.yield() else Thread.onSpinWait()
                }
                if (stop) return@Thread
                val t = trial!!
                t.telling = true
                t.mailbox.tell(t.msg)
                done.incrementAndGet()
            }
        }.apply { isDaemon = true; start() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        var trials = 0
        var lost = 0
        var processed = 0
        var stopped = 0
        var firstLost = -1
        while (System.nanoTime() < deadline && trials < 5_000_000) {
            val t = Trial()
            trial = t
            val r = ++trials
            round.set(r)
            var n = 0
            while (!t.telling) {
                if (++n > 1000) Thread.yield() else Thread.onSpinWait()
            }
            t.mailbox.destroy(null)
            t.executor.runAll()
            while (done.get() < r) Thread.onSpinWait()
            t.executor.runAll()
            val p = t.delivery.processed.get(2)
            val s = t.delivery.stopped.get(2)
            check(p + s <= 1) { "message 2 delivered twice: processed=$p stopped=$s" }
            when {
                p == 1 -> processed++
                s == 1 -> stopped++
                else -> {
                    lost++
                    if (firstLost < 0) firstLost = r
                }
            }
        }
        stop = true
        sender.join(5000)
        println("trials=$trials lost=$lost (first at trial $firstLost) processed=$processed stopped=$stopped")
        if (lost > 0) {
            throw AssertionError(
                "$lost of $trials messages were neither processed nor handed to onTbActorStopped"
            )
        }
    }
}

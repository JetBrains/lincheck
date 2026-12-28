// Tool gap bisection (found with termux NewInputWakeupTest, where the experimental checker completed no execution
// under sc and timed out under jmm, while the classic checker ran 5000 invocations). The variants add the parts of
// that litmus program one at a time: the FakeLooper (synchronized + wait/notify over a java.util.ArrayDeque), an
// AtomicBoolean flag, the ByteQueue, and the order of the root thread's join() and quit message (B1-B4), then the
// writes that fill the queue, with and without the flag (C1-C4). B5 is the whole program.
// Every variant terminates on a JVM and returns the value stated next to it.
package com.termux.terminal

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val NEW = 1
private const val QUIT = -1

/** B1, 1: one message from a spawned thread; the root joins that thread, then sends the quit message. */
fun looperJoinThenQuit(): Int {
    val looper = FakeLooper()
    var handled = 0
    val main = thread { while (looper.next() != QUIT) handled++ }
    val sender = thread { looper.sendEmptyMessage(NEW) }
    sender.join()
    looper.sendEmptyMessage(QUIT)
    main.join()
    return handled
}

/** B2, 0 or 1: as B1, but the root sends the quit message before joining the sender. */
fun looperQuitThenJoin(): Int {
    val looper = FakeLooper()
    var handled = 0
    val main = thread { while (looper.next() != QUIT) handled++ }
    val sender = thread { looper.sendEmptyMessage(NEW) }
    looper.sendEmptyMessage(QUIT)
    sender.join()
    main.join()
    return handled
}

/** B3, 1: B1 plus the AtomicBoolean flag of TerminalSession (CAS before sending, reset when handled). */
fun looperWithFlag(): Int {
    val looper = FakeLooper()
    val pending = AtomicBoolean()
    var handled = 0
    val main = thread {
        while (true) {
            val what = looper.next()
            if (what == QUIT) break
            pending.set(false)
            handled++
        }
    }
    val sender = thread { if (pending.compareAndSet(false, true)) looper.sendEmptyMessage(NEW) }
    sender.join()
    looper.sendEmptyMessage(QUIT)
    main.join()
    return handled
}

/** B4, 1: B1 plus the ByteQueue: the sender writes one byte before its message, the main thread reads it. */
fun looperWithQueue(): Int {
    val looper = FakeLooper()
    val queue = ByteQueue(2)
    var got = 0
    val main = thread {
        val buf = ByteArray(2)
        while (true) {
            val what = looper.next()
            if (what == QUIT) break
            got += queue.read(buf, false)
        }
    }
    val sender = thread {
        queue.write(byteArrayOf(7), 0, 1)
        looper.sendEmptyMessage(NEW)
    }
    sender.join()
    looper.sendEmptyMessage(QUIT)
    main.join()
    return got
}

/** C1/C2, [chunks]: B4 with [chunks] writes of one byte into a queue of [capacity], a message after each write. */
fun looperWithQueueWrites(capacity: Int, chunks: Int): Int {
    val looper = FakeLooper()
    val queue = ByteQueue(capacity)
    var got = 0
    val main = thread {
        val buf = ByteArray(capacity)
        while (true) {
            val what = looper.next()
            if (what == QUIT) break
            got += queue.read(buf, false)
        }
    }
    val sender = thread {
        for (b in 1..chunks) {
            queue.write(byteArrayOf(b.toByte()), 0, 1)
            looper.sendEmptyMessage(NEW)
        }
    }
    sender.join()
    looper.sendEmptyMessage(QUIT)
    main.join()
    return got
}

class ToolGapLooperTest {
    private fun check(model: Model) {
        val variants = listOf<Triple<String, () -> Int, Set<Int>>>(
            Triple("B1 looper, join then quit", ::looperJoinThenQuit, setOf(1)),
            Triple("B2 looper, quit then join", ::looperQuitThenJoin, setOf(0, 1)),
            Triple("B3 looper + AtomicBoolean", ::looperWithFlag, setOf(1)),
            Triple("B4 looper + ByteQueue", ::looperWithQueue, setOf(1)),
        )
        val results = LinkedHashMap<String, Pair<Exploration<Int>, Set<Int>>>()
        for ((name, f, allowed) in variants) {
            val e = explore(model, invocations = 2_000) { f() }
            println("$name: $e")
            results[name] = e to allowed
        }
        val full = explore(model, invocations = 2_000) { newInputWakeup(false, 2, 3) }
        println("B5 NewInputWakeupTest protocol, 3 chunks, queue of 2 (reader waits for space): $full")
        // Second round: which part of B5 makes every execution incomplete.
        val second = listOf<Triple<String, () -> Any, Set<Any>>>(
            Triple("C1 looper + 3 writes into a queue of 2 (writer waits), no flag", { looperWithQueueWrites(2, 3) }, setOf(3)),
            Triple("C2 looper + 3 writes into a queue of 4, no flag", { looperWithQueueWrites(4, 3) }, setOf(3)),
            Triple("C3 protocol, 3 chunks, queue of 4", { newInputWakeup(false, 4, 3) }, setOf("1,2,3|max=1")),
            Triple("C4 protocol, 2 chunks, queue of 2", { newInputWakeup(false, 2, 2) }, setOf("1,2|max=1")),
        )
        val secondResults = LinkedHashMap<String, Pair<Exploration<Any>, Set<Any>>>()
        for ((name, f, allowed) in second) {
            val e = explore(model, invocations = 2_000) { f() }
            println("$name: $e")
            secondResults[name] = e to allowed
        }
        for ((name, r) in results) {
            val (e, allowed) = r
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exceptions, see above" }
            check(e.values.isNotEmpty() && allowed.containsAll(e.distinctValues)) { "$name: no completed execution / wrong values" }
        }
        for ((name, r) in secondResults) {
            val (e, allowed) = r
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exceptions, see above" }
            check(e.values.isNotEmpty() && allowed.containsAll(e.distinctValues)) { "$name: no completed execution / wrong values" }
        }
        check(full.failure == null && full.values.isNotEmpty()) { "B5: no completed execution" }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(500) { check(looperJoinThenQuit() == 1) }
        Lincheck.runConcurrentTest(500) { check(looperQuitThenJoin() in 0..1) }
        Lincheck.runConcurrentTest(500) { check(looperWithFlag() == 1) }
        Lincheck.runConcurrentTest(500) { check(looperWithQueue() == 1) }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}

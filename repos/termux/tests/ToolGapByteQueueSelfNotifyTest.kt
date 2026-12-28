// Verifier's reduction of termux's tool gap G1 (ToolGapLooperTest, variant B5: sc ends with exhausted=true completed=0).
//
// Hypothesis under test: the cause is the defect canal's verifier found (repos/canal/tests/ToolGapConditionSelfSignalTest.kt):
// under sc/jmm a wait can be completed by a notify that its own thread issued before waiting. In B5 the only thread
// that both notifies and waits on one monitor is the input reader: ByteQueue.write notifies when the queue was empty
// (ByteQueue.java:103) and, two writes later, waits on the full queue (line 72). The main thread reads without
// blocking, so in a JVM that notify never wakes anybody.
//
// Programs (every one terminates in a JVM, see the companion object):
//   selfNotify(true)   W: synchronized(m) { notify; while (!ready) wait }   S: synchronized(m) { ready = true; notify }
//   selfNotify(false)  control: the same without W's notify. Two interleavings each (S first, W first).
//   protocol(REAL)     B5 verbatim: TerminalSession's MSG_NEW_INPUT protocol (NewInputWakeupTest), 3 one-byte writes
//                      into the real ByteQueue of 2.
//   protocol(COPY)     the same over OneByteQueue, ByteQueue's monitor protocol for one-byte writes and non-blocking
//                      reads, with the writer's notify when the queue was empty.
//   protocol(NO_SELF)  the same over OneByteQueue without that notify: the only change is that the writer never
//                      notifies the monitor it later waits on. The JVM behaviour is the same (nobody waits on an
//                      empty queue).
package com.termux.terminal

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class SelfNotifyBox {
    @JvmField var ready = false
}

fun selfNotify(notifyBeforeWait: Boolean): Int {
    val m = java.lang.Object()
    val box = SelfNotifyBox()
    val w = thread {
        synchronized(m) {
            if (notifyBeforeWait) m.notify()
            while (!box.ready) m.wait()
        }
    }
    val s = thread {
        synchronized(m) {
            box.ready = true
            m.notify()
        }
    }
    w.join()
    s.join()
    return 1
}

/** ByteQueue's monitor protocol (ByteQueue.java:20-51, 58-107) for one-byte writes and non-blocking reads. */
class OneByteQueue(private val capacity: Int, private val notifyWhenWasEmpty: Boolean) {
    private val buffer = ByteArray(capacity)
    private var head = 0
    private var stored = 0

    @Synchronized
    fun write(b: Byte) {
        while (stored == capacity) (this as java.lang.Object).wait()
        val wasEmpty = stored == 0
        buffer[(head + stored) % capacity] = b
        stored++
        if (notifyWhenWasEmpty && wasEmpty) (this as java.lang.Object).notify()
    }

    @Synchronized
    fun read(out: ByteArray): Int {
        if (stored == 0) return 0
        val wasFull = stored == capacity
        var n = 0
        while (stored > 0) {
            out[n++] = buffer[head]
            head = (head + 1) % capacity
            stored--
        }
        if (wasFull) (this as java.lang.Object).notify()
        return n
    }
}

const val REAL = 0
const val COPY = 1
const val NO_SELF = 2

/** NewInputWakeupTest's program (resetAfterRead = false) over the queue [kind]; returns "<bytes>|max=<n>". */
fun protocol(kind: Int, capacity: Int, chunks: Int): String {
    val real = if (kind == REAL) ByteQueue(capacity) else null
    val copy = if (kind == REAL) null else OneByteQueue(capacity, kind == COPY)
    val pending = AtomicBoolean()
    val looper = FakeLooper()
    val received = StringBuilder()
    val main = thread {
        val receiveBuffer = ByteArray(capacity)
        while (true) {
            val what = looper.next()
            if (what == -1) break
            if (what == 1) pending.set(false)
            val bytesRead = if (real != null) real.read(receiveBuffer, false) else copy!!.read(receiveBuffer)
            for (i in 0 until bytesRead) {
                if (received.isNotEmpty()) received.append(',')
                received.append(receiveBuffer[i].toInt())
            }
        }
    }
    val inputReader = thread {
        for (b in 1..chunks) {
            if (real != null) real.write(byteArrayOf(b.toByte()), 0, 1) else copy!!.write(b.toByte())
            if (pending.compareAndSet(false, true) && !looper.sendEmptyMessage(1)) pending.set(false)
        }
    }
    inputReader.join()
    looper.sendEmptyMessage(-1)
    main.join()
    return "$received|max=${looper.max()}"
}

private const val EXPECTED = "1,2,3|max=1"

class ToolGapByteQueueSelfNotifyTest {
    private fun <T> show(name: String, e: Exploration<T>) {
        println("== $name: exhausted=${e.exhausted} completed=${e.values.size + e.exceptions.size} " +
            "values=${e.values.groupingBy { it }.eachCount()} exceptions=${e.exceptions.size} failure=${e.failure != null}")
        println(e.stats)
        val f = e.failure ?: return
        val lines = f.lines()
        println("-- failure (head):")
        lines.take(25).forEach { println("   $it") }
        println("-- failure (wait/notify events of the execution graph):")
        for ((i, line) in lines.withIndex()) {
            if ("Wait^" in line || ": Notify" in line || "livelock" in line || "deadlock" in line) {
                println("   $line")
                if ("Wait^rsp" in line && i + 1 < lines.size) println("   ${lines[i + 1]}")
            }
        }
    }

    @Test
    fun sc() {
        show("selfNotify(true) under SC", explore(Model.SC, invocations = 500) { selfNotify(true) })
        show("selfNotify(false) under SC (control)", explore(Model.SC, invocations = 500) { selfNotify(false) })
        show("protocol(REAL, 2, 3) under SC", explore(Model.SC, invocations = 2_000) { protocol(REAL, 2, 3) })
        show("protocol(COPY, 2, 3) under SC", explore(Model.SC, invocations = 2_000) { protocol(COPY, 2, 3) })
        show("protocol(NO_SELF, 2, 3) under SC", explore(Model.SC, invocations = 2_000) { protocol(NO_SELF, 2, 3) })
    }

    @Test
    fun jmm() {
        show("selfNotify(true) under JMM", explore(Model.JMM, invocations = 500) { selfNotify(true) })
        show("selfNotify(false) under JMM (control)", explore(Model.JMM, invocations = 500) { selfNotify(false) })
        show("protocol(REAL, 2, 3) under JMM", explore(Model.JMM, invocations = 300) { protocol(REAL, 2, 3) })
        show("protocol(NO_SELF, 2, 3) under JMM", explore(Model.JMM, invocations = 300) { protocol(NO_SELF, 2, 3) })
    }

    companion object {
        init {
            // The JVM result of each program with real threads, outside the checkers.
            repeat(200) {
                check(selfNotify(true) == 1)
                check(selfNotify(false) == 1)
                for (kind in intArrayOf(REAL, COPY, NO_SELF)) check(protocol(kind, 2, 3) == EXPECTED) { "JVM: $kind" }
            }
            println("HUNT_JVM all programs: 200 real-thread runs each with the expected result")
        }
    }
}

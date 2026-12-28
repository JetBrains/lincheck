// termux-app @29e2f153 — the MSG_NEW_INPUT wakeup protocol of com.termux.terminal.TerminalSession
// (added on 2026-12-10 by commit 5b507a89, PR #5230, issue #5229), around the real ByteQueue.
//
// TerminalSession cannot be built off-device: the reader half runs in an anonymous Thread that initializeEmulator()
// starts after the native JNI.createSubprocess(), the main-thread half is an android.os.Handler subclass.
// So both halves are transcribed here line for line, over the real ByteQueue and a real AtomicBoolean:
//
//   TermSessionInputReader (TerminalSession.java:144-152):
//     if (!mProcessToTerminalIOQueue.write(buffer, 0, read)) return;
//     if (mNewInputMessagePending.compareAndSet(false, true) &&
//         !mMainThreadHandler.sendEmptyMessage(MSG_NEW_INPUT)) {
//         mNewInputMessagePending.set(false);
//     }
//   MainThreadHandler.handleMessage (lines 355-360):
//     if (msg.what == MSG_NEW_INPUT) mNewInputMessagePending.set(false);
//     int bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false);
//     if (bytesRead > 0) { mEmulator.append(mReceiveBuffer, bytesRead); ... }
//
// The Looper is a FIFO message queue (FakeLooper) that the main thread drains until a quit message, which the
// test sends after the reader has finished (like Looper.quitSafely(): it is handled after every queued message).
// The receive buffer has the capacity of the queue, as in TerminalSession (64 KiB both, lines 45 and 349).
//
// Property: once the looper has handled every queued message, the terminal has received every byte the reader
// wrote, and at most one MSG_NEW_INPUT was ever queued at a time (the purpose of the flag).
// A lost wakeup shows up either as missing bytes or as a deadlock (the reader waits for space in a full queue,
// the main thread waits for a message).
package com.termux.terminal

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val MSG_NEW_INPUT = 1
private const val MSG_QUIT = -1

/** A Looper's message queue: FIFO, blocking take by one thread; counts the MSG_NEW_INPUT messages queued at the same time. */
class FakeLooper {
    private val lock = java.lang.Object()
    private val messages = java.util.ArrayDeque<Int>()
    private var queuedNewInput = 0
    private var maxQueuedNewInput = 0

    fun sendEmptyMessage(what: Int): Boolean {
        synchronized(lock) {
            messages.addLast(what)
            if (what == MSG_NEW_INPUT && ++queuedNewInput > maxQueuedNewInput) maxQueuedNewInput = queuedNewInput
            lock.notify() // one waiter: the main thread
        }
        return true
    }

    fun next(): Int {
        synchronized(lock) {
            while (messages.isEmpty()) lock.wait()
            val what = messages.removeFirst()
            if (what == MSG_NEW_INPUT) queuedNewInput--
            return what
        }
    }

    fun max(): Int = synchronized(lock) { maxQueuedNewInput }
}

/**
 * The reader writes [chunks] chunks of 1 byte (bytes 1, 2, 3) into a queue of [capacity] bytes; with 3 chunks and
 * capacity 2 it waits for space when the main thread lags. The receive buffer has the capacity of the queue.
 * Returns "<bytes received by the terminal>|max=<most MSG_NEW_INPUT queued at once>".
 *
 * @param resetAfterRead control: the main thread clears the flag after reading instead of before
 *   (the order the comment at TerminalSession.java:353-354 warns against); the test must catch it.
 */
fun newInputWakeup(resetAfterRead: Boolean, capacity: Int, chunks: Int): String {
    val queue = ByteQueue(capacity)
    val pending = AtomicBoolean()
    val looper = FakeLooper()
    val received = StringBuilder()
    val main = thread {
        val receiveBuffer = ByteArray(capacity)
        while (true) {
            val what = looper.next()
            if (what == MSG_QUIT) break
            if (!resetAfterRead && what == MSG_NEW_INPUT) pending.set(false)
            val bytesRead = queue.read(receiveBuffer, false)
            if (resetAfterRead && what == MSG_NEW_INPUT) pending.set(false)
            for (i in 0 until bytesRead) {
                if (received.isNotEmpty()) received.append(',')
                received.append(receiveBuffer[i].toInt())
            }
        }
    }
    val inputReader = thread {
        for (b in 1..chunks) {
            val buffer = byteArrayOf(b.toByte())
            if (!queue.write(buffer, 0, 1)) return@thread
            if (pending.compareAndSet(false, true) && !looper.sendEmptyMessage(MSG_NEW_INPUT)) {
                pending.set(false)
            }
        }
    }
    inputReader.join()
    looper.sendEmptyMessage(MSG_QUIT)
    main.join()
    return "$received|max=${looper.max()}"
}

private const val EXPECTED = "1,2,3|max=1"

class NewInputWakeupTest {
    /**
     * Under sc/jmm only the non-blocking configuration (queue of 4) is explored: the experimental checker completes no
     * execution of the blocking one (queue of 2, the reader waits for space; ToolGapLooperTest, variant B5).
     * The classic checker checks both.
     */
    private fun checkModel(model: Model) {
        val e = explore(model, invocations = 5_000) { newInputWakeup(false, 4, 3) }
        println("protocol, queue of 4: $e")
        // Control: the reversed order loses the last wakeup; the checker must find an outcome other than EXPECTED.
        val control = explore(model, invocations = 5_000) { newInputWakeup(true, 4, 3) }
        println("control (reset after read), queue of 4: $control")
        check(control.failure != null || control.distinctValues.any { it != EXPECTED }) {
            "control: the lost wakeup of the reversed order was not found"
        }
        check(e.failure == null && e.exceptions.isEmpty()) { "protocol: failure or exception, see above" }
        check(e.distinctValues == setOf(EXPECTED)) { "protocol: unexpected outcomes ${e.distinctValues}" }
    }

    @Test fun classic() {
        for (capacity in intArrayOf(2, 4)) {
            var controlCaught = false
            try {
                Lincheck.runConcurrentTest(5_000) {
                    val o = newInputWakeup(true, capacity, 3)
                    check(o == EXPECTED) { "control: $o" }
                }
            } catch (e: LincheckAssertionError) {
                println("control (reset after read), queue of $capacity, caught:\n$e")
                controlCaught = true
            }
            check(controlCaught) { "control: the lost wakeup of the reversed order was not found" }
            Lincheck.runConcurrentTest(5_000) {
                val o = newInputWakeup(false, capacity, 3)
                check(o == EXPECTED) { "protocol: $o" }
            }
        }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

// Verifier of animeko (run 3): a two-thread racer for the real-thread checks of F1, F2 and F3 (no Lincheck).
// Two long-lived worker threads start every round together; each task first spins a random number of times,
// so that over many rounds the two tasks meet at every offset.
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

class VerifyTwoThreads : AutoCloseable {
    @Volatile private var round = 0
    @Volatile private var stopped = false
    @Volatile private var taskA: () -> Unit = {}
    @Volatile private var taskB: () -> Unit = {}
    private val doneA = AtomicInteger()
    private val doneB = AtomicInteger()

    init {
        worker("verify-A", { taskA }, doneA)
        worker("verify-B", { taskB }, doneB)
    }

    private fun worker(name: String, task: () -> (() -> Unit), done: AtomicInteger) {
        Thread({
            var seen = 0
            while (true) {
                var r = round
                while (r == seen && !stopped) { Thread.onSpinWait(); r = round }
                if (stopped) return@Thread
                seen = r
                try { task()() } catch (e: Throwable) { e.printStackTrace() }
                done.set(r)
            }
        }, name).apply { isDaemon = true; start() }
    }

    /** Runs [a] on one thread and [b] on the other, together; `true` when both finished within [timeoutMs]. */
    fun race(a: () -> Unit, b: () -> Unit, timeoutMs: Long): Boolean {
        taskA = a; taskB = b
        val r = round + 1
        round = r
        val start = System.nanoTime()
        val deadline = start + timeoutMs * 1_000_000L
        while (doneA.get() != r || doneB.get() != r) {
            val now = System.nanoTime()
            if (now > deadline) return false
            if (now - start < 200_000L) Thread.onSpinWait() else LockSupport.parkNanos(100_000L)
        }
        return true
    }

    fun aDone(): Boolean = doneA.get() == round
    fun bDone(): Boolean = doneB.get() == round

    /** Waits until both tasks of the current round have finished. */
    fun awaitRound() {
        val r = round
        while (doneA.get() != r || doneB.get() != r) LockSupport.parkNanos(100_000L)
    }

    override fun close() { stopped = true }
}

fun verifySpin(n: Int) {
    var i = 0
    while (i < n) { Thread.onSpinWait(); i++ }
}

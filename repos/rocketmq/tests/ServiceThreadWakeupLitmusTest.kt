// RocketMQ 5.5.1 — org.apache.rocketmq.common.ServiceThread: wakeup() against waitForRunning().
// 5.5.1 replaced the CountDownLatch2-based protocol, which lost wakeups (upstream issue #10543), by
// LockSupport.park/unpark on a volatile `thread` field and an AtomicBoolean `hasNotified`; the source says
// "the loop re-checks hasNotified, so no wakeup can be lost" (ServiceThread.java:123-124).
//
// Each block terminates only if every waitForRunning() returns, so a lost wakeup shows up as a deadlock
// reported by the checker (the checker treats parkNanos as park: a timeout never fires; the interval is one
// hour anyway). The returned value is the number of completed wait rounds.
import org.apache.rocketmq.common.CountDownLatch2
import org.apache.rocketmq.common.ServiceThread
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val ONE_HOUR_MS = 3_600_000L

/** A ServiceThread whose wait round can be run by a test thread; `rounds` counts the completed rounds. */
class WakeupProbe : ServiceThread() {
    @JvmField var rounds = 0

    override fun run() {}

    override fun onWaitEnd() {
        rounds++
    }

    fun waitRound() = waitForRunning(ONE_HOUR_MS)
}

/**
 * Control, not library code of 5.5.1: wakeup() and waitForRunning() as ServiceThread had them up to 5.5.0
 * (copied from the rocketmq-all-5.5.0 tag), on the library's CountDownLatch2, which 5.5.1 still ships.
 */
class PreFixWakeupProtocol {
    private val hasNotified = AtomicBoolean(false)
    private val waitPoint = CountDownLatch2(1)
    @JvmField var rounds = 0

    fun wakeup() {
        if (hasNotified.compareAndSet(false, true)) {
            waitPoint.countDown()
        }
    }

    fun waitRound() {
        if (hasNotified.compareAndSet(true, false)) {
            rounds++
            return
        }
        waitPoint.reset()
        try {
            waitPoint.await(ONE_HOUR_MS, TimeUnit.MILLISECONDS)
        } finally {
            hasNotified.set(false)
            rounds++
        }
    }
}

class ServiceThreadWakeupLitmusTest {
    /** One wait round, one wakeup. */
    private fun oneWaker(model: Model): Exploration<Int> = explore(model) {
        val svc = WakeupProbe()
        val waiter = thread { svc.waitRound() }
        val waker = thread { svc.wakeup() }
        waiter.join(); waker.join()
        svc.rounds
    }

    /** One wait round, two concurrent wakeups: the second one may find the notification already pending. */
    private fun twoWakers(model: Model): Exploration<Int> = explore(model) {
        val svc = WakeupProbe()
        val waiter = thread { svc.waitRound() }
        val waker1 = thread { svc.wakeup() }
        val waker2 = thread { svc.wakeup() }
        waiter.join(); waker1.join(); waker2.join()
        svc.rounds
    }

    /**
     * Two wait rounds run by two threads, one after the other ("also handles restart", ServiceThread.java:115):
     * the second wakeup may still read the first, finished thread from the `thread` field.
     */
    private fun handOver(model: Model): Exploration<Int> = explore(model) {
        val svc = WakeupProbe()
        val first = thread { svc.waitRound() }
        svc.wakeup()
        first.join()
        val second = thread { svc.waitRound() }
        svc.wakeup()
        second.join()
        svc.rounds
    }

    /** The first program on the protocol of 5.5.0. */
    private fun preFix(model: Model): Exploration<Int> = explore(model) {
        val old = PreFixWakeupProtocol()
        val waiter = thread { old.waitRound() }
        val waker = thread { old.wakeup() }
        waiter.join(); waker.join()
        old.rounds
    }

    private fun report(name: String, expectedRounds: Int, body: () -> Exploration<Int>): Boolean =
        try {
            val e = body()
            println("== $name")
            println(e)
            println(e.stats)
            val ok = e.failure == null && e.exceptions.isEmpty() && e.exhausted &&
                e.distinctValues == setOf(expectedRounds)
            println("== $name: " + (if (ok) "OK" else "NOT OK") + " (expected: exhausted, no deadlock, only $expectedRounds completed round(s))")
            ok
        } catch (t: Throwable) {
            println("== $name: explore threw $t")
            t.printStackTrace(System.out)
            false
        }

    private fun fixedProtocol(model: Model) {
        // Runs the static initializer of ServiceThread (logger set-up) before the checked executions.
        WakeupProbe().also { it.wakeup(); it.waitRound() }
        val one = report("$model: one waker", 1) { oneWaker(model) }
        val two = report("$model: two wakers", 1) { twoWakers(model) }
        val restart = report("$model: hand-over", 2) { handOver(model) }
        check(one && two && restart) { "see the outcomes above" }
    }

    /** Control: does the checker report the lost wakeup of upstream issue #10543 on the protocol of 5.5.0? */
    private fun control(model: Model): Boolean =
        try {
            val e = preFix(model)
            println("== $model: control, protocol of 5.5.0, one waker")
            println(e)
            println(e.stats)
            val deadlock = e.failure != null
            println("== $model: control: " + if (deadlock) "deadlock reported, as expected" else "NO deadlock reported")
            deadlock
        } catch (t: Throwable) {
            println("== $model: control: explore threw $t")
            t.printStackTrace(System.out)
            false
        }

    @Test fun sc() = fixedProtocol(Model.SC)

    /** The protocol of 5.5.1 decides the verdict; the control runs afterwards and is only printed. */
    @Test fun jmm() {
        fixedProtocol(Model.JMM)
        PreFixWakeupProtocol().also { it.wakeup(); it.waitRound() }
        control(Model.JMM)
    }

    /** The control alone, under both models, as an assertion. */
    @Test fun preFixControl() {
        PreFixWakeupProtocol().also { it.wakeup(); it.waitRound() }
        val sc = control(Model.SC)
        val jmm = control(Model.JMM)
        check(sc && jmm) { "the control did not show the lost wakeup" }
    }
}

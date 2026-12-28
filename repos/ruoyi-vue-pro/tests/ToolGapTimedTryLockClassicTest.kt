// Verifier's reduction of the testing agent's limitation L2 ("a contended timed ReentrantLock.tryLock(1000 ms) makes
// the classic checker run past the timeout", seen with SseConnectionTest). Two operations race on one lock: one takes
// and releases it, the other waits for it with a timed tryLock. The results are constants, so no result can fail:
// the test only measures how long the classic checker needs for the same number of invocations with a timed tryLock
// of 1000 ms, of 0 ms, and with an untimed lock().
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

abstract class TimedLockBase {
    protected val lock = ReentrantLock()
    private var counter = 0

    @Operation fun hold(): Int {
        lock.lock()
        try { counter++ } finally { lock.unlock() }
        return 0
    }

    protected fun timed(millis: Long): Int {
        if (lock.tryLock(millis, TimeUnit.MILLISECONDS)) {
            try { counter++ } finally { lock.unlock() }
        }
        return 0
    }
}

class TimedLock1000 : TimedLockBase() {
    @Operation fun waiter(): Int = timed(1000)
}

class TimedLock0 : TimedLockBase() {
    @Operation fun waiter(): Int = timed(0)
}

class UntimedLock : TimedLockBase() {
    @Operation fun waiter(): Int {
        lock.lock()
        try { } finally { lock.unlock() }
        return 0
    }
}

class ToolGapTimedTryLockClassicTest {
    private fun settings(holder: kotlin.reflect.KFunction<*>, waiter: kotlin.reflect.KFunction<*>) = LincheckSettings {
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(holder) }
                    thread { actor(waiter) }
                }
            }
        }
    }

    private fun time(name: String, block: () -> Unit) {
        val t = System.nanoTime()
        println("START $name")
        block()
        println("DONE $name millis=${(System.nanoTime() - t) / 1_000_000}")
    }

    @Test fun classic() {
        time("untimed lock()") { Lincheck.runConcurrentTest(settings(UntimedLock::hold, UntimedLock::waiter), UntimedLock::class.java) }
        time("tryLock(0 ms)") { Lincheck.runConcurrentTest(settings(TimedLock0::hold, TimedLock0::waiter), TimedLock0::class.java) }
        time("tryLock(1000 ms)") { Lincheck.runConcurrentTest(settings(TimedLock1000::hold, TimedLock1000::waiter), TimedLock1000::class.java) }
    }
}

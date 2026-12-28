// Tool gap met with the master TaskContextImpl (TaskContextFixedTest, scenario 1): a timed Object.wait in a loop
// that recomputes its remaining time from System.nanoTime(), the shape of TaskContextImpl.awaitListenerInvocationHandover
// (master TaskContextImpl.scala:444-459). Under the checkers System.nanoTime() is a constant, so the remaining time
// never shrinks; a real JVM releases the monitor in wait() and the notifier sets `done`. Expected: waitForDone()
// returns true in every execution (the deadline is one day away). Observed with TaskContextImplFixed: classic reports
// "All unfinished threads are in livelock" after 5001 iterations of the wait loop, with the notifier blocked on the
// monitor; sc and jmm time out.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapTimedWaitDeadlineTest {
    private val lock = Object()
    private var done = false   // guarded by lock

    @Operation fun waitForDone(): Boolean = synchronized(lock) {
        val deadline = System.nanoTime() + 86_400_000_000_000L
        var remaining = deadline - System.nanoTime()
        while (!done && remaining > 0) {
            (lock as java.lang.Object).wait(maxOf(1L, remaining / 1_000_000L))
            remaining = deadline - System.nanoTime()
        }
        done
    }

    @Operation fun setDone() = synchronized(lock) {
        done = true
        (lock as java.lang.Object).notifyAll()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapTimedWaitDeadlineTest::waitForDone) }
                    thread { actor(ToolGapTimedWaitDeadlineTest::setDone) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

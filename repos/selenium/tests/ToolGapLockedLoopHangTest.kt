// Verifier's reduction of tool gap G2 (ToolGapLockedHashScanHangTest), without HashMap or a fair lock:
// two threads run update(), which holds a ReentrantLock while it sums a 16-slot IntArray eight times.
// Every operation ends; each returns 0 and the post part reads 2.
//
// Mechanism (lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/):
// - BoundedLoopDetector.computeLoopDecision (LoopDetector.kt:259-268) asks for a thread switch at every 10th
//   iteration of ANY loop (loopIterationsBeforeThreadSwitch = 10), so each 16-iteration scan of the lock holder
//   hands control to the waiter;
// - the classic checker lets every park end at once as a spurious wake-up (ModelCheckingStrategy.kt:73, 753-758),
//   so the waiter's AbstractQueuedSynchronizer.acquire loop keeps iterating, 10 iterations per switch;
// - the waiter's iteration count is kept across the switches and reaches loopBound = 50 after six scans of the
//   holder; the loop is not "running alone" (the holder can run), so unlessRunningAlone (ManagedStrategy.kt:2524-2528)
//   does not lift the bound, and the run fails with "The execution has hung".
// Verifier's runs (out/verify-logs/ToolGapLockedLoopHangTest.*.log):
// classic (defaults): FAIL, "The execution has hung", the waiter at iteration 51 while the holder is in its 6th scan;
// classicNoAwait (the await-loop analysis of the mall gap off): FAIL the same way, so that heuristic is not involved;
// classicSwitch100 (loopIterationsBeforeThreadSwitch = 100): FAIL earlier, with no holder loop at all: the waiter's
// spurious-wake-up loop runs 50 iterations in one burst, so with the switch above the bound any contended lock "hangs";
// classicBound1000 (loopBound = 1000): PASS, 1000 invocations.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

class ToolGapLockedLoopHangTest {
    private val lock = ReentrantLock()
    private val data = IntArray(16)

    @Operation fun update(): Int {
        lock.lock()
        try {
            var sum = 0
            for (pass in 0 until 8) {
                for (i in 0 until 16) sum += data[i]
            }
            data[15]++
            return sum - 8 * (data[15] - 1)
        } finally {
            lock.unlock()
        }
    }

    @Operation fun total(): Int = data[15]

    private fun options(awaitLoops: Boolean = true, switchAfter: Int = 10, bound: Int = 50) = LincheckSettings {
        modelChecking {
            loopDetection {
                awaitLoopsAnalysisEnabled = awaitLoops
                loopIterationsBeforeThreadSwitch = switchAfter
                loopBound = bound
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapLockedLoopHangTest::update) }
                    thread { actor(ToolGapLockedLoopHangTest::update) }
                }
                post { actor(ToolGapLockedLoopHangTest::total) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun classicNoAwait() = Lincheck.runConcurrentTest(options(awaitLoops = false), this::class.java)
    @Test fun classicSwitch100() = Lincheck.runConcurrentTest(options(switchAfter = 100), this::class.java)
    @Test fun classicBound1000() = Lincheck.runConcurrentTest(options(bound = 1000), this::class.java)
}

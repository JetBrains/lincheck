// util-core 24.2.0 — com.twitter.util.Memoize.snappable: a thread-safe memo table.
//
// Contract (Memoize.scala:47-66): "Thread-safe memoization for a function. [...] If the computation has
// side-effects, they will happen exactly once per input, even if multiple threads attempt to memoize the same
// input at one time [...] Only one value will be computed at a time."
//
// Suspicion (§3a item 2): the memo table `memo` is a plain `var` (Memoize.scala:86), written under the monitor
// (lines 108, 145, 153) but read without it on the fast path of `apply` (line 162: "Look in the (possibly
// stale) memo table"). A stale read must only send the caller to the locked slow path, never return a wrong
// value or compute an input twice. The function counts its calls per key, so a second computation of a key
// returns 10 * k + 2 instead of 10 * k + 1.
import com.twitter.util.Memoize
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class MemoizeTest {
    private val memo: Memoize.Snappable<Int, Int> = Memoize.snappable(CountingFunction())

    @Operation fun apply(@Param(name = "key") k: Int): Int = memo.apply(k)

    // Second version: the first one also had a `snap()` operation (a synchronized snapshot, sorted with Kotlin's
    // `sorted()`); the checker hung instrumenting kotlin.collections.ArraysKt inside it under `jmm`, and the random
    // scenarios with several snapshots timed out under `sc` and `classic` (out/logs/MemoizeTest.run1-snap.*).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads miss on the same keys at once: one computes, the other waits on its latch
            // or finds the finished value through the racy fast path.
            addCustomScenario {
                parallel {
                    thread { actor(MemoizeTest::apply, 2); actor(MemoizeTest::apply, 3) }
                    thread { actor(MemoizeTest::apply, 3); actor(MemoizeTest::apply, 2) }
                }
                post { actor(MemoizeTest::apply, 2) }
            }
            // Key 2 is memoized before the threads start (read on the fast path); key 3 is raced.
            addCustomScenario {
                initial { actor(MemoizeTest::apply, 2) }
                parallel {
                    thread { actor(MemoizeTest::apply, 2); actor(MemoizeTest::apply, 3) }
                    thread { actor(MemoizeTest::apply, 3); actor(MemoizeTest::apply, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TwitterWarmUp.ensure() } }
}

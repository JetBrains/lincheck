// Verifier's control for F1: the same scenario as FindingLRUMapClearTest, meant to run WITHOUT
// -XX:ActiveProcessorCount=1. On this 8-CPU machine PrivateMaxEntriesMap has 4 read buffers (64 slots), so
// clear()'s slot loop runs 64 times; the loop bound is raised above that instead of shrinking the buffers.
import com.fasterxml.jackson.databind.util.LRUMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyLRUMapClearLoopBoundTest {
    private val map = LRUMap<Int, Int>(4, 100)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun clear() = map.clear()

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 500
                loopIterationsBeforeThreadSwitch = 500
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyLRUMapClearLoopBoundTest::put, 2, 1) }
                    thread { actor(VerifyLRUMapClearLoopBoundTest::put, 3, 2) }
                }
                post {
                    actor(VerifyLRUMapClearLoopBoundTest::clear)
                    actor(VerifyLRUMapClearLoopBoundTest::get, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

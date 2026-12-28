// Lettuce 7.9.0 — BoundedAsyncPool, maxTotal = 1: makeObject0 reads the object count before it increments the
// creation counter, so a creation that finishes in between is counted in neither, and two acquires of an empty
// pool both create an object.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Two acquires of an empty pool with maxTotal = 1: sequentially one gets an object and one "exhausted".
class FindingBoundedPoolMaxTotalTest {
    private val pool = newPool()

    @Operation fun acquire(): String = if (pool.acquire().isCompletedExceptionally) "exhausted" else "ok"
    @Operation fun objectCount(): Int = pool.objectCount

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBoundedPoolMaxTotalTest::acquire) }
                    thread { actor(FindingBoundedPoolMaxTotalTest::acquire) }
                }
                post { actor(FindingBoundedPoolMaxTotalTest::objectCount) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

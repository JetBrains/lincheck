// Tool gap G2, second trigger; see ToolGapTests.kt and RESULT.md, "Tool gaps and limitations met".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ArrayBox { @Volatile var array: IntArray? = null }

/**
 * G2, second trigger (event-structure checker). The result of `array.clone()` is written to a field
 * (as PackedAggregation.copy() of resilience4j does): the same "Expected to replay event" error on replay.
 * Expected: classic PASS, sc FAIL (internal error), jmm FAIL (internal error).
 */
class ToolGapClonedArrayValueTest {
    private val source = IntArray(2)
    private val box = ArrayBox()

    @Operation fun put() { box.array = source.clone() }
    @Operation fun size(): Int = box.array?.size ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapClonedArrayValueTest::put) }
                    thread { actor(ToolGapClonedArrayValueTest::size) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

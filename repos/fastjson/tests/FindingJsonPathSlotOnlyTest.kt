// fastjson 1.2.84 — F3, the second shape only (verifier). Two threads evaluate a fresh, shared JSONPath "$.a".
// FindingJsonPathEvalTest.jmm reports the reader re-reading the plain field `segments` as null after it got the array
// (JSONPath.java:119-120): read-read incoherence of one plain field, which no hardware shows. Here a
// NullPointerException of that kind ("Cannot read the array length" at line 119, "Cannot load from object array" at
// line 120) is counted as the value 2, so the test fails only if the checker produces the other shape: the reader gets
// the published array (line 87) but its slot 0 is still the default null of `new Segment[level]` (explain(),
// JSONPath.java:1999-2001), and eval() throws at `segment.eval(...)` (line 121). Any other exception is rethrown.
import com.alibaba.fastjson.JSONPath
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingJsonPathSlotOnlyTest {
    private val path = JSONPath("$.a")
    private val root = java.util.HashMap<String, Any>().apply { put("a", 2) }

    @Operation
    fun eval(): Any? = try {
        path.eval(root)
    } catch (e: NullPointerException) {
        val m = e.message ?: throw e
        if (m.startsWith("Cannot read the array length") || m.startsWith("Cannot load from object array")) 2 else throw e
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingJsonPathSlotOnlyTest::eval) }
                    thread { actor(FindingJsonPathSlotOnlyTest::eval) }
                }
                post { actor(FindingJsonPathSlotOnlyTest::eval) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Fj.ensure() } }
}

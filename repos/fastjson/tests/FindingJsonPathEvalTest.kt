// fastjson 1.2.84 — a shared JSONPath that two threads evaluate for the first time. init() stores the parsed
// segments with a plain store (`this.segments = parser.explain()`, JSONPath.java:87); explain() fills the array it
// returns with System.arraycopy right before (lines 1999-2001). A second thread that reads the new array may read its
// default null slot and eval() throws NullPointerException at `segment.eval(...)` (lines 119-121).
import com.alibaba.fastjson.JSONPath
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingJsonPathEvalTest {
    private val path = JSONPath("$.a")
    private val root = java.util.HashMap<String, Any>().apply { put("a", 2) }

    @Operation fun eval(): Any? = path.eval(root)

    // A fresh path; two threads evaluate it for the first time.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingJsonPathEvalTest::eval) }
                    thread { actor(FindingJsonPathEvalTest::eval) }
                }
                post { actor(FindingJsonPathEvalTest::eval) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Fj.ensure() } }
}

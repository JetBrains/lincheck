// Tool gap met with FindingAreaListInitRaceTest: under the experimental checker (sc, jmm) an operation that parses a
// short JSON text with fastjson (com.alibaba:fastjson 2.0.66, the fastjson2 compatibility API that ProvinceCityArea
// uses) is reported as "The execution has hung". No concurrency: one thread, one call, the classes loaded and
// initialised before the run.
import com.alibaba.fastjson.JSONObject
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapFastjsonParseTest {
    /**
     * The parse of `ProvinceCityArea.initAreaList` (line 142) on the test's `static/pca.json`, without the resource read.
     */
    @Operation
    fun parse(): String = JSONObject.parseObject(TEXT).getJSONObject("110100").getString("110101")

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapFastjsonParseTest::parse) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val TEXT = """{"86":{"110000":"北京市"},"110000":{"110100":"北京市"},"110100":{"110101":"东城区","110102":"西城区"}}"""

        init {
            // Loads and initialises the fastjson classes outside the analysed executions.
            check(ToolGapFastjsonParseTest().parse() == "东城区")
        }
    }
}

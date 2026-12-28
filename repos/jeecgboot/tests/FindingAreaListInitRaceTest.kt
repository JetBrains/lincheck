// jeecgboot/JeecgBoot @ 909c804 — org.jeecg.common.constant.ProvinceCityArea (the "pca" bean): the double-checked
// lazy initialisation publishes the volatile area list first and fills it afterwards, so a concurrent first call sees
// a partly filled list and returns "" for a valid area code.
import org.jeecg.common.constant.ProvinceCityArea
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAreaListInitRaceTest {
    // A fresh bean per execution: its area list is an instance field, loaded on the first call.
    private val pca = ProvinceCityArea()

    /**
     * The text of an area code ("province/city/district"), as `getText` returns it.
     * The test classpath holds a reduced `static/pca.json` (tests/resources): the three levels of Beijing's
     * Dongcheng and Xicheng districts, copied from the upstream file.
     */
    @Operation fun text(code: Int): String = pca.getText(code.toString())

    // Two first calls at the same time. Sequentially every call returns the full path:
    // 110101 -> "北京市/北京市/东城区", 110102 -> "北京市/北京市/西城区".
    private fun options() = LincheckSettings {
        // Added after the first run (out/logs/FindingAreaListInitRaceTest.*.log, default 30 s): under sc the first
        // execution, which also instruments the fastjson classes it meets, was reported as hung (see RESULT.md, G1).
        invocationTimeoutMs = 100_000
        modelChecking {
            // fastjson and the resource read loop over the input; keep the classic checker from treating those loops
            // as spin loops (defect L24 b).
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingAreaListInitRaceTest::text, 110101) }
                    thread { actor(FindingAreaListInitRaceTest::text, 110102) }
                }
                post { actor(FindingAreaListInitRaceTest::text, 110102) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisation of fastjson, commons-io and the class loader's resource lookup outside the analysed
            // executions; this bean is thrown away.
            check(ProvinceCityArea().getText("110101") == "北京市/北京市/东城区")
        }
    }
}

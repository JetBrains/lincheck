// alibaba/p3c @ 6c59c8c (com.alibaba.p3c:p3c-pmd:2.1.1) — control for FindingMethodTooLongSharedRuleMinTest: the same
// scenario, but every analysis gets its own MethodTooLongRule object, as PMD's own processors do (a deep copy of the
// rules per thread, PmdRunnable.java:63) and as the plugin's batch path does (getRuleSets() in AliLocalInspectionToolProvider
// builds new rules for every file). The library is unchanged; only the sharing of the rule object is removed.
import com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FixedMethodTooLongRulePerCallTest {
    @Operation fun checkA(): Int = P3cFixtures.violations(MethodTooLongRule(), P3cFixtures.A, "A.java")
    @Operation fun checkB(): Int = P3cFixtures.violations(MethodTooLongRule(), P3cFixtures.B, "B.java")

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FixedMethodTooLongRulePerCallTest::checkA) }
                    thread { actor(FixedMethodTooLongRulePerCallTest::checkB) }
                }
            }
        }
    }

    @Test fun classic() { P3cFixtures.warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { P3cFixtures.warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { P3cFixtures.warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

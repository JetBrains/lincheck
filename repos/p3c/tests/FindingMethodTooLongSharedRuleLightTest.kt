// alibaba/p3c @ 6c59c8c (com.alibaba.p3c:p3c-pmd:2.1.1) — a lighter form of FindingMethodTooLongSharedRuleMinTest for
// the event-structure checkers: the second thread analyses C.java, a two-line method that never violates, so only the
// failing execution reaches PMD's violation code (message formatting, JavaRuleViolation). The race is the same.
import com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMethodTooLongSharedRuleLightTest {
    // One rule object for every file, as AliPmdInspection holds it.
    private val rule = MethodTooLongRule()

    @Operation fun checkA(): Int = P3cFixtures.violations(rule, P3cFixtures.A, "A.java")
    @Operation fun checkC(): Int = P3cFixtures.violations(rule, P3cFixtures.C, "C.java")

    // Sequentially checkA() and checkC() are both 0, in either order.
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
                    thread { actor(FindingMethodTooLongSharedRuleLightTest::checkA) }
                    thread { actor(FindingMethodTooLongSharedRuleLightTest::checkC) }
                }
            }
        }
    }

    @Test fun classic() { P3cFixtures.warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { P3cFixtures.warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { P3cFixtures.warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

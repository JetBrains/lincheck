// alibaba/p3c @ 6c59c8c (com.alibaba.p3c:p3c-pmd:2.1.1) — MethodTooLongRule keeps the comment map of the file it
// analyses in an instance field; one rule object analysing two files at once counts the comments of the wrong file:
// a false "method too long" on A.java, a missed one on B.java.
// File name "n/a": AbstractAliRule resolves types on every call (see P3cFixtures.violations);
// FindingMethodTooLongSharedRuleMinTest is the same scenario without the type resolution.
import com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMethodTooLongSharedRuleTest {
    // One rule object for every file, as AliPmdInspection holds it.
    private val rule = MethodTooLongRule()

    @Operation fun checkA(): Int = P3cFixtures.violations(rule, P3cFixtures.A, "n/a")
    @Operation fun checkB(): Int = P3cFixtures.violations(rule, P3cFixtures.B, "n/a")

    // Two inspection threads analyse A.java and B.java with the same rule object.
    // Sequentially checkA() is 0 and checkB() is 1, in either order.
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingMethodTooLongSharedRuleTest::checkA) }
                    thread { actor(FindingMethodTooLongSharedRuleTest::checkB) }
                }
            }
        }
    }

    @Test fun classic() { P3cFixtures.warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { P3cFixtures.warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { P3cFixtures.warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

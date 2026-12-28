// hutool 5.8.48 — CacheableAnnotationAttribute.getValue() returns null to a second caller: the double-checked
// lazy initialisation sets the volatile flag valueInvoked = true (CacheableAnnotationAttribute.java:50) before it
// computes and stores the volatile value (line 51), so a thread that reads the flag (line 47) between the two
// returns the field's default null (line 55).
// Run with HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647" (getValue() calls Method.invoke).
import cn.hutool.core.annotation.CacheableAnnotationAttribute
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCacheableAttributeNullTest {
    private val attribute =
        CacheableAnnotationAttribute(FakeAnnotation(), FakeAnnotation::class.java.getMethod("name"))

    @Operation fun getValue(): Any? = attribute.getValue()

    // A fresh attribute; two threads read its value for the first time.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCacheableAttributeNullTest::getValue) }
                    thread { actor(FindingCacheableAttributeNullTest::getValue) }
                }
                post { actor(FindingCacheableAttributeNullTest::getValue) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

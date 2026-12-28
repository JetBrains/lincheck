// hutool 5.8.48 — CacheableAnnotationAttribute.isValueEquivalentToDefaultValue() publishes the default value
// through two plain fields: defaultValue = attribute.getDefaultValue(); defaultValueInvoked = true;
// (CacheableAnnotationAttribute.java:61-62). Another thread that reads defaultValueInvoked == true (line 60) has no
// happens-before edge to the store of defaultValue and may compare the value with a stale null (line 64).
// The value is computed in the initial part, so getValue() only reads the volatile fields and the SC race of
// getValue() (FindingCacheableAttributeNullTest) cannot happen here.
// Run with HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647" (getValue() calls Method.invoke).
import cn.hutool.core.annotation.CacheableAnnotationAttribute
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCacheableAttributeDefaultTest {
    // @Tag without arguments: the value of name() is its default "dflt".
    private val attribute = CacheableAnnotationAttribute(
        Tagged::class.java.getAnnotation(Tag::class.java), Tag::class.java.getMethod("name"))

    @Operation fun getValue(): Any? = attribute.getValue()
    @Operation fun isDefault(): Boolean = attribute.isValueEquivalentToDefaultValue()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingCacheableAttributeDefaultTest::getValue) }
                parallel {
                    thread { actor(FindingCacheableAttributeDefaultTest::isDefault) }
                    thread { actor(FindingCacheableAttributeDefaultTest::isDefault) }
                }
                post { actor(FindingCacheableAttributeDefaultTest::isDefault) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

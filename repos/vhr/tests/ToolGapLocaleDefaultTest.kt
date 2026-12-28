// Tool gap (found with vhr): under the experimental checker (sc and jmm), the read of the static field
// Locale.defaultLocale inside Locale.getDefault() (Locale.java:924, JDK 17) takes its value from the Init event but
// returns the String "" (String#94 in out/logs/org.javaboy.vhr.config.FindingConcurrentLoginsTest.jmm.log, line 493),
// and the caller fails with "ClassCastException: class java.lang.String cannot be cast to class java.util.Locale".
// The constructors of spring-test's MockHttpServletRequest and MockHttpServletResponse call Locale.getDefault().
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.mock.web.MockHttpServletResponse
import java.util.Locale

class ToolGapLocaleDefaultTest {
    // The trigger seen in the vhr login test: a new mock response (MockHttpServletResponse.java:112 reads
    // Locale.getDefault()). Expected: the default locale's name from both threads.
    @Operation fun mockResponse(): String = MockHttpServletResponse().locale.toString()

    // The same read without spring-test.
    @Operation fun jdkLocale(): String = Locale.getDefault().toString()

    private fun options(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(op) }
                    thread { actor(op) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(ToolGapLocaleDefaultTest::mockResponse), this::class.java)
    @Test fun sc() = options(ToolGapLocaleDefaultTest::mockResponse).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(ToolGapLocaleDefaultTest::mockResponse).model(Model.JMM).checkOrFail(this::class.java)
    @Test fun scJdk() = options(ToolGapLocaleDefaultTest::jdkLocale).model(Model.SC).checkOrFail(this::class.java)
}

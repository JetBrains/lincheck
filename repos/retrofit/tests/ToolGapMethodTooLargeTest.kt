// Verifier's reducer of the agent's tool gap G1. Under sc/jmm, Lincheck's instrumentation of
// retrofit2.RequestFactory$Builder.parseParameterAnnotation (3,048 bytes of bytecode in retrofit-3.0.0.jar) exceeds
// the JVM's 64 KB limit on a method's code: ASM throws MethodTooLargeException, Lincheck logs "Unable to transform
// retrofit2/RequestFactory$Builder, proceeding without instrumentation", and the whole class runs uninstrumented.
// One thread parses the annotations of a valid service method once; the result itself is correct ("GET").
// Look for the warning in the log: present under sc, absent under classic.
package retrofit2

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapMethodTooLargeTest {
    private val retrofit: Retrofit = Fixture.base

    @Operation fun parse(): String =
        RequestFactory.parseAnnotations(retrofit, TestService::class.java, Fixture.good).httpMethod

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10
            addCustomScenario {
                parallel { thread { actor(ToolGapMethodTooLargeTest::parse) } }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}

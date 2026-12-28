// Verifier's reduction of G1, with no Keycloak code and no concurrency: one thread, one operation.
// Lincheck answers System.nanoTime() (and currentTimeMillis) with the constant 1337 inside the analysed code
// (DeterministicTimeMethodDescriptor.kt:21), but the test-class constructor and the sequential specification run outside
// it and read the real clock. A start time taken in the constructor is then later than every time read in an operation:
// the monotonic clock runs backwards, which no JVM does, and the elapsed-time idiom `System.nanoTime() - start` is
// negative. The sequential specification (real clock throughout) answers false, the analysed run true.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapNanoTimeInConstructorTest {
    private val start = System.nanoTime()

    @Operation fun elapsedIsNegative(): Boolean = System.nanoTime() - start < 0

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapNanoTimeInConstructorTest::elapsedIsNegative) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Checker pitfall found with Keycloak's AbstractLastSessionRefreshStore (first version of the refresh-store tests,
// out/logs/v1/): inside the analysed code Lincheck answers System.currentTimeMillis() (and nanoTime) with the constant
// 1337 (DeterministicTimeMethodDescriptor.kt:21), but the test instance is created outside it and reads the real
// clock. A timestamp taken in the constructor is then in the future of every timestamp taken in an operation, and a
// class that compares the two (a "last run" time, a creation time, an expiry) misbehaves under all three checkers.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapClockInConstructorTest {
    private val createdAt = System.currentTimeMillis()

    /** On a real JVM the wall clock does not go back by decades between construction and the first operation. */
    @Operation fun clockWentBack(): Boolean = System.currentTimeMillis() < createdAt

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapClockInConstructorTest::clockWentBack) }
                    thread { actor(ToolGapClockInConstructorTest::clockWentBack) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

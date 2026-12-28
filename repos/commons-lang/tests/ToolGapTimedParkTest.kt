// Verifier's reproducer of tool gap T1: the event-structure checker treats LockSupport.parkNanos as a park without
// timeout. On a JVM, nap() returns 1 after 1 ms (nobody calls unpark); under sc/jmm the thread waits for an unpark
// event that never comes and the run is reported as a deadlock. classic lets every park return (spurious wake-up).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.LockSupport

class ToolGapTimedParkTest {
    @Operation fun nap(): Int { LockSupport.parkNanos(1_000_000L); return 1 }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapTimedParkTest::nap) }
                    thread { actor(ToolGapTimedParkTest::nap) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

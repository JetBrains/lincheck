// Verifier's check of the agent's workaround for G2: FindingServerAckRollbackTest (unforced ack(1) || rollback(2))
// with one change, a `String.format("%d", 1)` before the run, so that the JDK's locale providers
// (CLDRLocaleProviderAdapter.<clinit>, reached from the String.format of MemoryMetaManager.java:152 when rollback(2)
// comes first) are initialised outside it. Fewer invocations (200) and a 60 s invocation timeout, so that a
// hang and a completed run can be told apart within one script call. The scenario, the server and the operations
// are those of FindingServerAckRollbackTest.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class ToolGapClinitWarmupServerTest {
    private var server: EmbeddedServer? = null
    private fun s(): EmbeddedServer {
        var x = server
        if (x == null) {
            x = EmbeddedServer()
            server = x
        }
        return x
    }

    @Operation fun getWithoutAck(): String = s().getWithoutAck()
    @Operation fun ack(batchId: Int): String = s().ack(batchId)
    @Operation fun rollback(batchId: Int): String = s().rollback(batchId)

    private fun options(): LincheckSettings = LincheckSettings {
        invocationTimeoutMs = 60_000
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapClinitWarmupServerTest::getWithoutAck)
                    actor(ToolGapClinitWarmupServerTest::getWithoutAck)
                }
                parallel {
                    thread { actor(ToolGapClinitWarmupServerTest::ack, 1) }
                    thread { actor(ToolGapClinitWarmupServerTest::rollback, 2) }
                }
                post { actor(ToolGapClinitWarmupServerTest::getWithoutAck) }
            }
        }
    }

    @Test fun classic() {
        check(String.format("%d", 1) == "1")
        println("HUNT_CLDR uninitialised before the run: ${cldrUninitialised()}")
        Lincheck.runConcurrentTest(options(), this::class.java)
        println("HUNT_SUMMARY classic with warm-up passed")
    }
}

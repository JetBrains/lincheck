// alibaba/canal 1.1.8 — CanalServerWithEmbedded: the streaming pattern the canal wiki documents ("get/ack
// asynchronous"): a getWithoutAck of the next batch overlaps the ack of the previous one.
//
// getWithoutAck holds the instance's monitor (CanalServerWithEmbedded.java:325-372) and ack does not (lines 395-438);
// both reach the store only through its single ReentrantLock.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ServerGetAckTest {
    // Created by the first operation (the initial part), inside the run; see EmbeddedServer.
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

    // Batch 1 = [e0,e1] is out. One thread fetches batch 2 while another acks batch 1; then batch 2 is acked and
    // the client fetches again. In either order: 2:[e2,e3] and ok; then ok and -1:[].
    private fun options(): LincheckSettings = LincheckSettings {
        invocationTimeoutMs = 90_000
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(ServerGetAckTest::getWithoutAck) }
                parallel {
                    thread { actor(ServerGetAckTest::getWithoutAck) }
                    thread { actor(ServerGetAckTest::ack, 1) }
                }
                post {
                    actor(ServerGetAckTest::ack, 2)
                    actor(ServerGetAckTest::getWithoutAck)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

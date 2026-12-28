// alibaba/canal 1.1.8 — CanalServerWithEmbedded: an ack of batch 1 that overlaps a rollback of batch 2 succeeds,
// the rollback succeeds too, and the next getWithoutAck hands out the events of the acknowledged batch 1 again.
//
// rollback(clientIdentity, batchId) holds the instance's monitor (CanalServerWithEmbedded.java:475-491), but
// ack(clientIdentity, batchId) does not (lines 395-438): it removes the batch from the meta manager (line 401) and
// only later acknowledges the store (line 437). A rollback that runs between the two resets the store's get cursor to
// the old ack cursor (MemoryEventStoreWithBuffer.rollback, line 488); the late store ack then moves the ack cursor
// past the get cursor.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingServerAckRollbackTest {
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
    @Operation fun rollback(batchId: Int): String = s().rollback(batchId)

    // Batches 1 = [e0,e1] and 2 = [e2,e3] are out. The client acks batch 1 and rolls batch 2 back, in batch order,
    // from two threads (the wiki's "get/ack asynchronous, ack/rollback submitted in order"); then it fetches again.
    // Sequentially:
    //   ack(1) first:      ack ok, rollback ok, then 3:[e2,e3] (batch 2's events, given back by the rollback);
    //   rollback(2) first: rollback CanalMetaManagerException (2 is not the oldest batch), ack ok,
    //                      then -1:[] (batch 2 is still out, nothing else is left).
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
                initial {
                    actor(FindingServerAckRollbackTest::getWithoutAck)
                    actor(FindingServerAckRollbackTest::getWithoutAck)
                }
                parallel {
                    thread { actor(FindingServerAckRollbackTest::ack, 1) }
                    thread { actor(FindingServerAckRollbackTest::rollback, 2) }
                }
                post { actor(FindingServerAckRollbackTest::getWithoutAck) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

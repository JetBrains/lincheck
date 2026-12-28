// alibaba/canal 1.1.8 — CanalServerWithEmbedded: an ack of batch 1 that overlaps a rollback of batch 2 succeeds,
// the rollback succeeds too, and the next getWithoutAck hands out the events of the acknowledged batch 1 again.
//
// The same race as FindingServerAckRollbackTest, whose unforced run hangs under every checker (a tool gap, see
// RESULT.md), with the one interleaving that matters forced: the ack thread is held at its call of
// canalInstance.getEventStore() right before the store ack (CanalServerWithEmbedded.java:437), after it has removed
// batch 1 from the meta manager (line 401) and moved the cursor (line 427), until the rollback of batch 2 has finished.
// The pause is in the test's CanalInstance fake (a plain getter in canal's own instances), so it only selects a
// schedule the scheduler may always pick; every line of ack, rollback, the meta manager and the store is canal's.
//
// The rollback resets the store's get cursor to the ack cursor (MemoryEventStoreWithBuffer.java:488), which still
// points before e0; the late store ack then moves the ack cursor to e1 (cleanUntil bounded by the batch's end sequence,
// lines 438-440 and 466), past the get cursor. The next getWithoutAck reads from the get cursor: batch 3 = [e0,e1].
//
// The client follows the wiki's streaming protocol ("get/ack asynchronous, ack/rollback submitted in order"): ack(1)
// and rollback(2) in batch order. Every sequential order gives "ok ok 3:[e2,e3]" (ack first) or
// "ok CanalMetaManagerException -1:[]" (rollback first: 2 is not the oldest batch, and batch 2 stays out).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CountDownLatch

class AckRollbackState {
    val server = EmbeddedServer()
    val reached = CountDownLatch(1)
    val resume = CountDownLatch(1)
    @Volatile var ackResult = "-"
    @Volatile var rollbackResult = "-"
}

class Acker(private val s: AckRollbackState) : Runnable {
    override fun run() {
        s.server.instance.pauseBeforeStore(Thread.currentThread(), s.reached, s.resume)
        s.ackResult = s.server.ack(1)
    }
}

class Roller(private val s: AckRollbackState) : Runnable {
    override fun run() {
        s.reached.await()
        s.rollbackResult = s.server.rollback(2)
        s.resume.countDown()
    }
}

fun ackRollbackProgram(): String {
    val s = AckRollbackState()
    s.server.getWithoutAck() // 1:[e0,e1]
    s.server.getWithoutAck() // 2:[e2,e3]
    val a = Thread(Acker(s))
    val r = Thread(Roller(s))
    a.start(); r.start()
    a.join(); r.join()
    return s.ackResult + " " + s.rollbackResult + " " + s.server.getWithoutAck()
}

val SEQUENTIAL_OUTCOMES = setOf("ok ok 3:[e2,e3]", "ok CanalMetaManagerException -1:[]")

class FindingServerAckRollbackScheduleTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(SEQUENTIAL_OUTCOMES.containsAll(e.distinctValues)) { "$label: outcomes ${e.distinctValues}" }
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 100) { ackRollbackProgram() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 100) { ackRollbackProgram() })

    @Test fun classic() = Lincheck.runConcurrentTest(100) {
        val outcome = ackRollbackProgram()
        check(outcome in SEQUENTIAL_OUTCOMES) { "ack(1) || rollback(2), then getWithoutAck: $outcome" }
    }
}

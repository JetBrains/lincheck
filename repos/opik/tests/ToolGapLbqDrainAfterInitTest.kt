// First reduction attempt for the hang of ClickHouseAppenderTest (scenario 1). It does NOT reproduce the hang: jmm
// PASS, 4 invocations, exploration exhausted (out/logs/ToolGapLbqDrainAfterInitTest.jmm.log); kept as a record of what
// was ruled out. The hang: the second thread's LinkedBlockingQueue.drainTo stops at takeLock.lock()
// (LinkedBlockingQueue.java:706 in JDK 17) although no other thread holds the lock; sc/jmm report "The execution has
// hung" with the thread running inside Lincheck's beforeMethodCall, classic runs into the timeout.
// The appender's sequence, without the appender: a bounded LinkedBlockingQueue created with the test instance; the
// initial part offers and drains on the first thread (signalNotEmpty/signalNotFull take the locks and signal their
// conditions), then the second thread drains while the first offers into a full queue (offer returns false without
// locking). Offers run under a monitor, as the appender's do (logback's AppenderBase.doAppend is synchronized).
// Every step is non-blocking, and no step can wait for another thread.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue

class ToolGapLbqDrainAfterInitTest {
    private val q = LinkedBlockingQueue<Int>(2)
    private val monitor = Any()

    @Operation fun offer(x: Int): Boolean = synchronized(monitor) { q.offer(x) }
    @Operation fun drainOne(): Int { val batch = java.util.ArrayList<Int>(1); return q.drainTo(batch, 1) }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            addCustomScenario {
                initial {
                    actor(ToolGapLbqDrainAfterInitTest::offer, 0)
                    actor(ToolGapLbqDrainAfterInitTest::drainOne)
                    actor(ToolGapLbqDrainAfterInitTest::offer, 1)
                    actor(ToolGapLbqDrainAfterInitTest::offer, 2)
                }
                parallel {
                    thread { actor(ToolGapLbqDrainAfterInitTest::offer, 3) }
                    thread { actor(ToolGapLbqDrainAfterInitTest::drainOne) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

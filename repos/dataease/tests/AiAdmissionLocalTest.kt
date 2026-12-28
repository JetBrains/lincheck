// dataease/dataease @ 22b2fe0 — io.dataease.ai.engine.runtime.AiAdmission, local mode: the admission queue of
// interactive AI attempts (capacity = interactiveConcurrency, FIFO waiting, an update barrier), all state under
// the AiAdmission monitor (AiAdmission.java:151-272). Checked for linearizability with capacity 1.
import io.dataease.ai.engine.runtime.AiAdmission
import io.dataease.ai.support.AiErrors
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray

class AiAdmissionLocalTest {
    private val policy = AdmissionSupport.policy()
    private val admission = AdmissionSupport.admission(policy)
    // Test bookkeeping in atomics, so that the test itself has no racy plain accesses.
    private val tickets = AtomicReferenceArray<AiAdmission.Ticket?>(2)
    private val owner = AtomicReference<String?>()

    private fun enter(slot: Int): String = try {
        val ticket = admission.enter(policy)
        tickets.set(slot, ticket)
        if (ticket.startedAt() != 0L) "running" else "queued"
    } catch (e: AiErrors.Failure) { e.safeCode() }

    private fun start(slot: Int): String {
        val ticket = tickets.get(slot) ?: return "none"
        return try { if (ticket.tryStart()) "running" else "waiting" } catch (e: AiErrors.Failure) { e.safeCode() }
    }

    private fun close(slot: Int): String {
        val ticket = tickets.get(slot) ?: return "none"
        ticket.close(); return "closed"
    }

    // One ticket per slot: a slot's enter never runs in two threads at once.
    @Operation(nonParallelGroup = "enter0") fun enter0() = enter(0)
    @Operation(nonParallelGroup = "enter1") fun enter1() = enter(1)
    @Operation fun start0() = start(0)
    @Operation fun start1() = start(1)
    @Operation fun close0() = close(0)
    @Operation fun close1() = close(1)

    // The configuration update barrier of AiConfigurationManage (beginUpdate ... finishUpdate).
    @Operation(nonParallelGroup = "update") fun begin(): String = try {
        owner.set(admission.beginUpdate(policy)); "updating"
    } catch (e: AiErrors.Failure) { e.safeCode() }
    @Operation(nonParallelGroup = "update") fun finish(): String {
        val o = owner.getAndSet(null) ?: return "none"
        admission.finishUpdate(o, policy, true); return "finished"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two requests arrive together for a capacity of one.
            addCustomScenario {
                parallel {
                    thread { actor(AiAdmissionLocalTest::enter0); actor(AiAdmissionLocalTest::start0) }
                    thread { actor(AiAdmissionLocalTest::enter1); actor(AiAdmissionLocalTest::start1) }
                }
                post { actor(AiAdmissionLocalTest::start0); actor(AiAdmissionLocalTest::start1) }
            }
            // The running attempt ends while a second one is admitted and polls for its turn.
            addCustomScenario {
                initial { actor(AiAdmissionLocalTest::enter0) }
                parallel {
                    thread { actor(AiAdmissionLocalTest::close0) }
                    thread { actor(AiAdmissionLocalTest::enter1); actor(AiAdmissionLocalTest::start1) }
                }
                post { actor(AiAdmissionLocalTest::start1) }
            }
            // A configuration update starts and ends while the running attempt ends and the queued one polls.
            addCustomScenario {
                initial { actor(AiAdmissionLocalTest::enter0); actor(AiAdmissionLocalTest::enter1) }
                parallel {
                    thread { actor(AiAdmissionLocalTest::begin); actor(AiAdmissionLocalTest::finish) }
                    thread { actor(AiAdmissionLocalTest::close0); actor(AiAdmissionLocalTest::start1) }
                }
                post { actor(AiAdmissionLocalTest::start1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

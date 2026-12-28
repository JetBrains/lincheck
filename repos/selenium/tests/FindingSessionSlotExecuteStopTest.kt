// Selenium 4.55.0 (selenium-grid) — SessionSlot.execute() throws a NullPointerException when the session stops
// while a command is being forwarded, instead of NoSuchSessionException.
//
// execute() reads the volatile currentSession twice (SessionSlot.java:178 and 182):
//     if (currentSession == null) throw new NoSuchSessionException(...);
//     return currentSession.execute(req);
// stop() sets currentSession = null in between (line 166). LocalNode forwards every WebDriver command through
// slot.execute (LocalNode.java:852) on a request thread, while the session is stopped on another thread
// (a DELETE /session from another client connection, or the Caffeine removal listener on a session timeout).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSessionSlotExecuteStopTest : SlotUnderTest() {
    @Operation fun start(): String = doStart(1)
    @Operation fun execute(): String = doExecute()
    @Operation fun stop(): String = doStop()

    // A running session s1; one thread forwards a command while another stops the session.
    // Sequentially execute() returns "s1" (before the stop) or "NoSuchSessionException" (after it).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingSessionSlotExecuteStopTest::start) }
                parallel {
                    thread { actor(FindingSessionSlotExecuteStopTest::execute) }
                    thread { actor(FindingSessionSlotExecuteStopTest::stop) }
                }
                post { actor(FindingSessionSlotExecuteStopTest::execute) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// komi-store @19eb7447 — DefaultDownloadOrchestrator: a pause that overlaps the enqueue of the same download is lost.
// One thread enqueues the download, another pauses it (`cancel`); `state` looks at it.
// `cancel` returns true when it found the entry: then it has asked the downloader to stop the transfer
// (`cancelDownload`, line 679, only called for an entry it read at line 674), which the fake counts.
// `enqueue` publishes the entry (lines 101-119) before it launches the job (lines 123-142) and records the job in
// `activeJobs` in a later locked block (lines 143-145). A `cancel` that runs in between finds the entry but no job
// (line 671), so it cancels nothing, finds no transfer to stop, and writes Paused (lines 707-720). The job then
// starts anyway: it overwrites Paused with Downloading (lines 200-206) and starts the transfer.
// Scenario 1: T1 enqueues and then looks; T2 pauses. cancel=true orders the enqueue before the cancel; a state()
//   that starts after the cancel finished must then see Paused/idle (Lincheck's classic checker verifies
//   real-time order). Paused/transferring or Downloading/transferring is the lost pause.
// Scenario 2, without relying on real-time order: T2 pauses and then looks. Linearizable outcomes: cancel=true and
//   Paused/idle (enqueue first), or cancel=false and Downloading/transferring or absent/idle (cancel first).
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

class FindingOrchestratorCancelTest {
    private val transfers = Transfers()
    private val orchestrator = orchestrator(transfers)

    // Returns a constant: `enqueue` returns a random id (line 966), and a Unit function whose last call is a suspend
    // call passes that call's result through (out/logs/run1-enqueue-returns-id/), which no sequential run can match.
    @Operation suspend fun enqueue(): Boolean {
        orchestrator.enqueue(spec())
        return true
    }

    /** Pauses the download; true when the orchestrator found it (it then called `cancelDownload`). */
    @Operation suspend fun cancel(): Boolean {
        val before = transfers.cancelCalls()
        orchestrator.cancel(PKG)
        return transfers.cancelCalls() > before
    }

    @Operation fun state(): String = describe(orchestrator, transfers)

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingOrchestratorCancelTest::enqueue)
                        actor(FindingOrchestratorCancelTest::state)
                    }
                    thread { actor(FindingOrchestratorCancelTest::cancel) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(FindingOrchestratorCancelTest::enqueue) }
                    thread {
                        actor(FindingOrchestratorCancelTest::cancel)
                        actor(FindingOrchestratorCancelTest::state)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpOrchestrator(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpOrchestrator(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpOrchestrator(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

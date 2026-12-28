// komi-store @19eb7447 — zed.rainxch.core.data.services.DefaultDownloadOrchestrator: the download queue. Its state
// is a MutableStateFlow map (`_downloads`) and a plain map of running jobs (`activeJobs`), both changed under the
// Mutex `stateMutex` (lines 62-67). `enqueue` adds the entry, launches the download job on `appScope` and only then
// records the job in `activeJobs`, in a second locked block (lines 101-145). `cancel` (the app's "pause") takes the
// job out of `activeJobs`, cancels it, asks the downloader to stop the transfer, waits for the job, and moves the
// entry to Paused (lines 670-721); `resume` restarts a Paused entry through `enqueue` (lines 723-760).
// Random scenarios over enqueue/cancel/resume/state for one package, fakes as described in KomiSupport.kt.
// Suspend operations: no post part allowed, so operationsAfter = 0.
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

/** Runs the enqueue/cancel/resume path once on a plain thread, so its classes load before the checker starts. */
fun warmUpOrchestrator() {
    silenceKermit()
    val transfers = Transfers()
    val o = orchestrator(transfers)
    runBlocking {
        o.enqueue(spec())
        val a = describe(o, transfers)
        o.cancel(PKG)
        val b = describe(o, transfers)
        o.resume(PKG)
        println("warm-up: after enqueue $a, after cancel $b, after resume ${describe(o, transfers)}")
        o.discard(PKG)
    }
}

class OrchestratorTest {
    private val transfers = Transfers()
    private val orchestrator = orchestrator(transfers)

    // Returns a constant: `enqueue` returns a random id (line 966), and a Unit function whose last call is a suspend
    // call passes that call's result through (out/logs/run1-enqueue-returns-id/), which no sequential run can match.
    @Operation suspend fun enqueue(): Boolean {
        orchestrator.enqueue(spec())
        return true
    }

    @Operation suspend fun cancel() = orchestrator.cancel(PKG)

    // Returns a constant for the same reason: `resume` ends in `restart` (line 726), which ends in `enqueue` (line 759),
    // so a resume that restarts the download can pass the random id through too (out/logs/run1-resume-returns-id/).
    @Operation suspend fun resume(): Boolean {
        orchestrator.resume(PKG)
        return true
    }

    @Operation fun state(): String = describe(orchestrator, transfers)

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 0
            // The first version ran out of the 120 s while minimizing (out/logs/run1-resume-returns-id/).
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() { warmUpOrchestrator(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpOrchestrator(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpOrchestrator(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

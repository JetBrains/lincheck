// penpot/penpot @31c139b4 — app.jobs/should-write? (backend/src/app/jobs.clj:845-872), the throttle gate of
// `app.jobs/heartbeat`: "true when the last recorded write for `job-id` is older than `interval` (or when there
// is none)". It records the write with `swap!` and reports the decision through a volatile that the update
// function sets on its "write" branch only; `swap!` re-runs the function when its compare-and-set loses, and a
// run that loses the race to the other caller leaves the volatile at true.
//
// Two heartbeats of the same job at the same instant, against a fresh registry: sequentially exactly one of
// them may write (true, then false — the post-part call must also see false).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingJobsThrottleDoubleWriteTest {
    companion object { init { Penpot.touch() } }

    private val heartbeats = Penpot.newThrottleState()

    /** `(should-write? heartbeats job-id now heartbeat-interval)`, as `heartbeat` calls it (jobs.clj:988). */
    @Operation fun shouldWrite(): Boolean = Penpot.heartbeatGate(heartbeats)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingJobsThrottleDoubleWriteTest::shouldWrite) }
                    thread { actor(FindingJobsThrottleDoubleWriteTest::shouldWrite) }
                }
                post { actor(FindingJobsThrottleDoubleWriteTest::shouldWrite) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

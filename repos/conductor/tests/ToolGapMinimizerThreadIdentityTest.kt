// Tool gap (verifier, from the agent's LocalOnlyLockTest note): the scenario minimizer moves the first or last actor
// of any parallel thread into the init or post part (ExecutionScenarioMinimization.kt, tryMinimize), and those parts
// run in the Java thread of parallel thread 1. An actor keeps the arguments it was generated with, including a
// ThreadIdGen thread id, although ThreadIdGen documents 0 for the init part and t+1 for the post part. For an
// operation whose result depends on the executing Java thread (an owned or re-entrant lock), the moved actor now runs
// on another client's thread, the minimized scenario "fails" for that reason alone, and Lincheck reports it instead of
// the original failure.
// Reproducer: a deliberately racy owner lock (check, then set the owner) and one random scenario,
// tryLock(1) || tryLock(2). Without minimization the report is the real race (both threads get true). With
// minimization the report is one Java thread running tryLock(1) and then tryLock(2): both true is the correct
// re-entrant result there, so the reported scenario is not a failure of the lock.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** An owner lock with a check-then-act race: two threads can both see it free and both take it. */
class CheckThenSetOwnerLock {
    @Volatile private var owner: Thread? = null

    fun tryLock(): Boolean {
        val me = Thread.currentThread()
        val current = owner
        if (current != null && current !== me) return false
        owner = me
        return true
    }
}

@Param(name = "t", gen = ThreadIdGen::class)
class ToolGapMinimizerThreadIdentityTest {
    private val lock = CheckThenSetOwnerLock()

    @Operation fun tryLock(@Param(name = "t") t: Int): Boolean = lock.tryLock()

    private fun options(minimize: Boolean) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 1
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 1
            operationsBefore = 0
            operationsAfter = 0
            sequentialSpecification = FirstTryLockWinsSpec::class.java
            minimizeFailedScenario = minimize
        }
    }

    @Test fun classic() {
        val full = options(minimize = false).failureOrNull(this::class.java)
        val minimized = options(minimize = true).failureOrNull(this::class.java)
        println("=== without minimization ===\n$full\n=== with minimization ===\n$minimized")
        check(full != null && minimized != null) { "the race was not found" }
        check(minimized!!.contains("Thread 2")) {
            "the minimizer reported a scenario in which tryLock(1) and tryLock(2) run on one Java thread"
        }
    }
}

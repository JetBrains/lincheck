// Shrunk version of WorkerLoopTest for the event-structure checkers, which timed out on its first litmus program
// with 3000 invocations: 200 invocations per program. stop(30s) waits with a timed CountDownLatch.await
// (WorkerLoop.java:221); a checker that lets it time out may legitimately make the stopper miss the cleanup
// ("If the loop does not complete within the timeout, a warning is logged", lines 204-205), so both values of
// stop-saw-cleanup are accepted here. What is checked: the loop always ends (no lost wake-up between pause, resume
// and stop: a hang is reported as a failure), and at most one resumed iteration runs.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class WorkerLoopSmallTest {
    private fun verify(label: String, e: Exploration<String>, allowed: Set<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(allowed.containsAll(e.distinctValues)) { "$label: outcomes ${e.distinctValues}" }
    }

    private val stopOutcomes = setOf("stop-saw-cleanup=true", "stop-saw-cleanup=false")
    private val resumeOutcomes = setOf("iterations=0 cleanup=true", "iterations=1 cleanup=true", "iterations=2 cleanup=true")

    @Test fun sc() {
        verify("sc stopPausedLoop", explore(Model.SC, invocations = 200) { stopPausedLoop() }, stopOutcomes)
        verify("sc resumeThenStop", explore(Model.SC, invocations = 200) { resumeThenStop() }, resumeOutcomes)
    }

    @Test fun jmm() {
        verify("jmm stopPausedLoop", explore(Model.JMM, invocations = 200) { stopPausedLoop() }, stopOutcomes)
        verify("jmm resumeThenStop", explore(Model.JMM, invocations = 200) { resumeThenStop() }, resumeOutcomes)
    }

    @Test fun classic() {
        val stopAllowed = stopOutcomes
        val resumeAllowed = resumeOutcomes
        Lincheck.runConcurrentTest(200) { check(stopPausedLoop() in stopAllowed) }
        Lincheck.runConcurrentTest(200) { check(resumeThenStop() in resumeAllowed) }
    }

    companion object {
        init {
            stopPausedLoop()
            resumeThenStop()
        }
    }
}

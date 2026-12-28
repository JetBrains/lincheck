// Kestra develop@a7e1237 — io.kestra.worker.WorkerLoop: pause/resume/stop of the loop that runs every worker
// consumer and sender (ReentrantLock + Condition, AtomicBoolean flags; the same protocol is copied in
// io.kestra.queue.AbstractSubscriber and io.kestra.scheduler.TriggerSchedulingLoop).
// Contract (WorkerLoop.java): "The loop terminates when the stop(Duration) method is called"; a paused loop
// "will block until resume() is called"; stop(timeout) waits for the loop to complete, cleanup() runs on exit.
// Litmus programs: the loop pauses itself after every iteration, so every run is bounded.
import io.kestra.worker.WorkerLoop
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import kotlin.concurrent.thread

class SelfPausingLoop : WorkerLoop("test-loop") {
    var iterations = 0      // written by the loop thread only
    var cleanedUp = false   // plain: stop(timeout) must still see it, through the loop's `stopped` latch

    override fun doOnLoop() {
        iterations++
        pause()
    }

    override fun cleanup() {
        cleanedUp = true
    }
}

/** A stop racing with the loop pausing itself: the loop must end, and stop(timeout) must see its cleanup. */
fun stopPausedLoop(): String {
    val loop = SelfPausingLoop()
    var seen = false
    val runner = thread { loop.run() }
    val stopper = thread {
        loop.stop(Duration.ofSeconds(30))
        seen = loop.cleanedUp
    }
    runner.join()
    stopper.join()
    return "stop-saw-cleanup=$seen"
}

/** A resume and a stop racing with the self-pausing loop: the loop must end after at most one resumed iteration. */
fun resumeThenStop(): String {
    val loop = SelfPausingLoop()
    val runner = thread { loop.run() }
    val controller = thread {
        loop.resume()
        loop.stop(Duration.ofSeconds(30))
    }
    runner.join()
    controller.join()
    return "iterations=${loop.iterations} cleanup=${loop.cleanedUp}"
}

class WorkerLoopTest {
    private fun verify(label: String, e: Exploration<String>, allowed: Set<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(allowed.containsAll(e.distinctValues)) { "$label: outcomes ${e.distinctValues}" }
    }

    private val resumeOutcomes = setOf("iterations=0 cleanup=true", "iterations=1 cleanup=true", "iterations=2 cleanup=true")

    @Test fun sc() {
        verify("sc stopPausedLoop", explore(Model.SC, invocations = 3000) { stopPausedLoop() }, setOf("stop-saw-cleanup=true"))
        verify("sc resumeThenStop", explore(Model.SC, invocations = 3000) { resumeThenStop() }, resumeOutcomes)
    }

    @Test fun jmm() {
        verify("jmm stopPausedLoop", explore(Model.JMM, invocations = 3000) { stopPausedLoop() }, setOf("stop-saw-cleanup=true"))
        verify("jmm resumeThenStop", explore(Model.JMM, invocations = 3000) { resumeThenStop() }, resumeOutcomes)
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(2000) { check(stopPausedLoop() == "stop-saw-cleanup=true") }
        Lincheck.runConcurrentTest(2000) { check(resumeThenStop() in setOf("iterations=0 cleanup=true", "iterations=1 cleanup=true", "iterations=2 cleanup=true")) }
    }

    companion object {
        init { // load the classes outside the checker
            stopPausedLoop()
            resumeThenStop()
        }
    }
}

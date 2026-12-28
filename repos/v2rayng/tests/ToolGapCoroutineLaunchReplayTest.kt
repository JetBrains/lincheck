// Reduced shape of the replay divergence met by RootServiceLifecycleTest under sc/jmm (out/logs/*.run2-*.log):
// a coroutine launched on a queue dispatcher, run by one thread while another cancels and joins its parent job.
// No v2rayNG code. sc/jmm explore the block as the harness does; scPrimed primes it in the same install first.
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

fun launchCancelJoin(): String {
    val dispatcher = QueueDispatcher()
    val parent = SupervisorJob()
    val ran = AtomicInteger(0)
    CoroutineScope(parent + dispatcher).launch { ran.incrementAndGet() }
    val io = thread { dispatcher.runAll() }
    val stopper = thread { runBlocking { parent.cancelAndJoin() } }
    io.join()
    stopper.join()
    return "ran=${ran.get()}"
}

class ToolGapCoroutineLaunchReplayTest {
    private fun run(model: Model) {
        printCoroutinesJar()
        println("warm-up on real threads: ${launchCancelJoin()}")
        val e = explore(model, invocations = 30, stopOnException = true) { launchCancelJoin() }
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "checker failure or exception, see the log" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(200) { launchCancelJoin() }
    @Test fun sc() = run(Model.SC)
    @Test fun jmm() = run(Model.JMM)

    /** The same exploration after one priming invocation in the same instrumentation install (PrimedExplore.kt). */
    @Test fun scPrimed() {
        printCoroutinesJar()
        println("warm-up on real threads: ${launchCancelJoin()}")
        val e = explorePrimed(Model.SC, prime = 1, invocations = 30) { launchCancelJoin() }
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "checker failure or exception, see the log" }
    }
}

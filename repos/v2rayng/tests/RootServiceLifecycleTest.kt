// v2rayNG @ ea08ab0 — RootServiceLifecycle (app/src/main/java/com/v2ray/ang/service/CoreRootService.kt:88-214):
// the start / stop / destroy coordination of the root-mode foreground service.
//
// In the app, onStartCommand() and onDestroy() run on the main thread, the setup (start the core, then install the
// iptables routing rules) runs on Dispatchers.IO, and requestStop() also runs on a Dispatchers.Default thread
// (CoreServiceManager.kt:511, in the MSG_STATE_RESTART branch). The class promises, in its KDoc
// and in the comment of onDestroy() (CoreRootService.kt:84-87, 153-158, 165-166), that teardown waits for an
// in-flight setup, so the rules are never left installed (or re-installed) after teardown, that the rules are
// removed before the core stops, and that teardown runs once.
//
// Each litmus program builds the class with fakes (atomics only) and a dispatcher whose queued task (the setup) runs
// on a thread of the program (the IO thread), drives one race, joins every thread and checks those promises.
// teardownTimeoutMs is Long.MAX_VALUE, so the programs check the promises for a setup that ends within the bounded
// wait of onDestroy(). With the production 10 s, withTimeoutOrNull schedules its timer on kotlinx.coroutines'
// DefaultExecutor thread (Delay.kt:52-53, DefaultExecutor.kt:94-95), which outlives the execution under the
// checkers' constant clock: all three reported "Concurrent test has hung" (out/logs/*.run1-timeout10s.log).
// A timeout of Long.MAX_VALUE schedules nothing (EventLoop.common.kt:236-246); the checkers could not reach the
// timeout branch anyway, since System.nanoTime() does not advance under them.
import com.v2ray.ang.service.RootServiceLifecycle
import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/**
 * The service's IO dispatcher: dispatched tasks are queued; the program runs them on its own "IO" thread with
 * [runAll]. Every program dispatches exactly one task (the setup) before it starts that thread, and checks at the
 * end that nothing was left in the queue.
 */
class QueueDispatcher : CoroutineDispatcher() {
    private val tasks = ConcurrentLinkedQueue<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        tasks.add(block)
    }

    fun runAll() {
        while (true) (tasks.poll() ?: return).run()
    }

    fun isIdle(): Boolean = tasks.isEmpty()
}

/** The lifecycle under test with fakes of the core, the routing rules and stopSelf(). */
class RootFixture(private val coreStartSucceeds: Boolean) {
    val core = AtomicBoolean(false)
    val rules = AtomicBoolean(false)
    val stopSelfCalls = AtomicInteger(0)
    val events = ConcurrentLinkedQueue<String>()
    val dispatcher = QueueDispatcher()

    internal val lifecycle = RootServiceLifecycle(
        ioDispatcher = dispatcher,
        teardownTimeoutMs = Long.MAX_VALUE,
        ensureForeground = {},
        isCoreRunning = { core.get() },
        startCoreLoop = {
            events.add("startCore")
            if (coreStartSucceeds) core.set(true)
            coreStartSucceeds
        },
        startRootProxy = {
            events.add("startRules")
            rules.set(true)
            true
        },
        stopRootProxy = {
            events.add("stopRules")
            rules.set(false)
        },
        stopCoreLoop = {
            events.add("stopCore")
            core.set(false)
        },
        stopSelf = { stopSelfCalls.incrementAndGet() },
        logInfo = {},
        logWarn = {},
        logError = { _, _ -> },
    )

    /** Call after onDestroy() returned and every thread was joined: the outcome, or an exception naming the broken promise. */
    fun verdict(extra: String = ""): String {
        val ev = events.toList()
        val outcome = ev.joinToString(",") + " | core=${core.get()} rules=${rules.get()} stopSelf=${stopSelfCalls.get()}$extra"
        val problems = mutableListOf<String>()
        if (rules.get()) problems += "routing rules still installed after onDestroy()"
        if (core.get()) problems += "core still running after onDestroy()"
        if (ev.count { it == "stopRules" } != 1 || ev.count { it == "stopCore" } != 1) problems += "teardown did not run exactly once"
        if (ev.indexOf("stopRules") > ev.indexOf("stopCore")) problems += "core stopped before the rules were removed"
        if (ev.lastIndexOf("startRules") > ev.indexOf("stopRules")) problems += "rules installed after teardown"
        if (ev.lastIndexOf("startCore") > ev.indexOf("stopCore")) problems += "core started after teardown"
        if (ev.count { it == "startCore" } > 1) problems += "setup ran twice"
        if (!coreStartSucceeds && "startRules" in ev) problems += "rules installed although the core did not start"
        if (!dispatcher.isIdle()) problems += "a dispatched task never ran"
        check(problems.isEmpty()) { "$outcome: $problems" }
        return outcome
    }
}

/** A stop request (restart path, another thread) and the onDestroy() it causes, while the setup runs on the IO thread. */
fun stopDuringSetup(): String {
    val f = RootFixture(coreStartSucceeds = true)
    f.lifecycle.onStartCommand()
    val io = thread { f.dispatcher.runAll() }
    val stopper = thread {
        f.lifecycle.requestStop()
        f.lifecycle.onDestroy()
    }
    stopper.join()
    io.join()
    return f.verdict()
}

/** A second start command and a stop request race with the setup; onDestroy() follows on a fresh thread. */
fun secondStartVersusStop(): String {
    val f = RootFixture(coreStartSucceeds = true)
    f.lifecycle.onStartCommand()
    val io = thread { f.dispatcher.runAll() }
    var second = 0
    val starter = thread { second = f.lifecycle.onStartCommand() }
    val stopper = thread { f.lifecycle.requestStop() }
    starter.join()
    stopper.join()
    thread { f.lifecycle.onDestroy() }.join()
    io.join()
    return f.verdict(" second=$second")
}

/** The core fails to start (setup calls stopSelf()) while onDestroy() arrives without a stop request. */
fun setupFailureVersusDestroy(): String {
    val f = RootFixture(coreStartSucceeds = false)
    f.lifecycle.onStartCommand()
    val io = thread { f.dispatcher.runAll() }
    thread { f.lifecycle.onDestroy() }.join()
    io.join()
    return f.verdict()
}

class RootServiceLifecycleTest {
    @Test fun classic() = classicAll(
        200,
        "stopDuringSetup" to Runnable { stopDuringSetup() },
        "secondStartVersusStop" to Runnable { secondStartVersusStop() },
        "setupFailureVersusDestroy" to Runnable { setupFailureVersusDestroy() },
    )

    @Test fun sc() = explorePrograms(Model.SC)

    @Test fun jmm() = explorePrograms(Model.JMM)

    private fun explorePrograms(model: Model) = exploreAll(
        model, budgetMillis = 90_000, cap = 2000,
        "stopDuringSetup" to { stopDuringSetup() },
        "secondStartVersusStop" to { secondStartVersusStop() },
        "setupFailureVersusDestroy" to { setupFailureVersusDestroy() },
    )
}

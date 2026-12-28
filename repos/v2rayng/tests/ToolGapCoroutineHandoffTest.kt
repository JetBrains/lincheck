// Verifier's reduction of G1 (ToolGapCoroutineLaunchReplayTest): does the replay divergence need kotlinx.coroutines,
// and does it need the coroutine to be created on one thread and run on another?
// Four programs, each with a second thread whose write races with the coroutine's write, so the checker replays:
//   stdlibSameThread  - kotlin.coroutines.createCoroutine, created and resumed by one forked thread
//                       (the shape of Lincheck's regression test of the L19 fix, CoroutineObjectsReplayTest);
//   stdlibHandoff     - the same coroutine created by the main thread and resumed by a forked thread;
//   launchSameThread  - kotlinx.coroutines launch on QueueDispatcher, launched and run by one forked thread;
//   launchHandoff     - launched by the main thread, run by a forked thread (G1 without the cancelAndJoin).
// Every program returns 1 or 2 (the last of the two volatile writes). explorePrimed (PrimedExplore.kt) primes each
// program once in the same instrumentation install, so the restart on lazy instrumentation is out of the picture.
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.createCoroutine
import kotlin.coroutines.resume

class HandoffTag(val id: Int) : AbstractCoroutineContextElement(HandoffTag) {
    companion object Key : CoroutineContext.Key<HandoffTag>
}

class HandoffOther : AbstractCoroutineContextElement(HandoffOther) {
    companion object Key : CoroutineContext.Key<HandoffOther>
}

class HandoffBox {
    @Volatile var value = 0
}

fun stdlibSameThread(): Int {
    val box = HandoffBox()
    val t1 = thread {
        val block: suspend () -> Unit = { box.value = coroutineContext[HandoffTag]!!.id }
        block.createCoroutine(Continuation(HandoffTag(1) + HandoffOther()) { it.getOrThrow() }).resume(Unit)
    }
    val t2 = thread { box.value = 2 }
    t1.join()
    t2.join()
    return box.value
}

fun stdlibHandoff(): Int {
    val box = HandoffBox()
    val block: suspend () -> Unit = { box.value = coroutineContext[HandoffTag]!!.id }
    val coroutine = block.createCoroutine(Continuation(HandoffTag(1) + HandoffOther()) { it.getOrThrow() })
    val t1 = thread { coroutine.resume(Unit) }
    val t2 = thread { box.value = 2 }
    t1.join()
    t2.join()
    return box.value
}

fun launchSameThread(): Int {
    val box = HandoffBox()
    val t1 = thread {
        val dispatcher = QueueDispatcher()
        CoroutineScope(SupervisorJob() + dispatcher).launch { box.value = 1 }
        dispatcher.runAll()
    }
    val t2 = thread { box.value = 2 }
    t1.join()
    t2.join()
    return box.value
}

fun launchHandoff(): Int {
    val box = HandoffBox()
    val dispatcher = QueueDispatcher()
    CoroutineScope(SupervisorJob() + dispatcher).launch { box.value = 1 }
    val t1 = thread { dispatcher.runAll() }
    val t2 = thread { box.value = 2 }
    t1.join()
    t2.join()
    return box.value
}

class ToolGapCoroutineHandoffTest {
    private fun runAll(model: Model) {
        printCoroutinesJar()
        val failed = mutableListOf<String>()
        // Non-capturing lambdas only: an object captured before the run is a replay hazard of its own (L16).
        val programs = listOf<Pair<String, () -> Int>>(
            "stdlibSameThread" to { stdlibSameThread() },
            "stdlibHandoff" to { stdlibHandoff() },
            "launchSameThread" to { launchSameThread() },
            "launchHandoff" to { launchHandoff() },
        )
        for ((name, program) in programs) {
            println("HUNT_VARIANT $name warm-up on real threads: ${program()}")
            val t0 = System.currentTimeMillis()
            val e = explorePrimed(model, prime = 1, invocations = 20, invocationTimeoutMs = 8_000, block = program)
            val ok = e.failure == null && e.exceptions.isEmpty() && e.values.toSet() == setOf(1, 2)
            val restarted = Regex("#Restarted\\s*=\\s*(\\d+)").find(e.stats)?.groupValues?.get(1)
            println(
                "HUNT_VARIANT $name [$model] ${if (ok) "PASS" else "FAIL"} in ${System.currentTimeMillis() - t0} ms: " +
                    "exhausted=${e.exhausted} values=${e.values.groupingBy { it }.eachCount()} " +
                    "exceptions=${e.exceptions.map { it.toString() }.toSet()} restarted=$restarted " +
                    "failure=${e.failure?.lineSequence()?.firstOrNull { it.isNotBlank() }}"
            )
            if (!ok) failed += name
        }
        check(failed.isEmpty()) { "variants that failed under $model: $failed" }
    }

    @Test fun sc() = runAll(Model.SC)
    @Test fun jmm() = runAll(Model.JMM)
}

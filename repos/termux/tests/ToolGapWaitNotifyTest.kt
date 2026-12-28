// First bisection step of the tool gap in ToolGapLooperTest (it does not reproduce it): a thread waits on a monitor
// until another thread sets a flag under the same monitor and wakes it. Four variants: notify() or notifyAll(),
// from a spawned thread or from the thread that runs the litmus block. Every variant terminates with the value 1.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class WakeFlag {
    @JvmField var set = false
}

fun waitThenWake(useNotifyAll: Boolean, wakeFromRoot: Boolean): Int {
    val lock = java.lang.Object()
    val flag = WakeFlag()
    val waiter = thread {
        synchronized(lock) {
            while (!flag.set) lock.wait()
        }
    }
    val wake = {
        synchronized(lock) {
            flag.set = true
            if (useNotifyAll) lock.notifyAll() else lock.notify()
        }
    }
    if (wakeFromRoot) wake() else thread { wake() }.join()
    waiter.join()
    return 1
}

class ToolGapWaitNotifyTest {
    private fun check(model: Model) {
        val results = LinkedHashMap<String, Exploration<Int>>()
        for (useNotifyAll in listOf(false, true)) {
            for (wakeFromRoot in listOf(false, true)) {
                val all = useNotifyAll
                val root = wakeFromRoot
                val e = explore(model, invocations = 500) { waitThenWake(all, root) }
                val name = (if (all) "notifyAll" else "notify") + (if (root) " from the root thread" else " from a spawned thread")
                println("$name: $e")
                results[name] = e
            }
        }
        for ((name, e) in results) {
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exceptions, see above" }
            check(e.values.isNotEmpty() && e.distinctValues == setOf(1)) { "$name: no completed execution / wrong values" }
        }
    }

    @Test fun classic() {
        for (useNotifyAll in listOf(false, true)) {
            for (wakeFromRoot in listOf(false, true)) {
                val all = useNotifyAll
                val root = wakeFromRoot
                Lincheck.runConcurrentTest(300) { check(waitThenWake(all, root) == 1) }
            }
        }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}

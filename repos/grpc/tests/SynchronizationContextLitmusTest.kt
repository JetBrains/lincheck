// grpc-api 1.85.1 — io.grpc.SynchronizationContext: "a queue of tasks that run in sequence" that owns no
// thread. Built from a ConcurrentLinkedQueue and an AtomicReference<Thread> with a flag-then-check drain loop:
// a submitter adds its task and then tries to become the draining thread; the draining thread clears the
// flag and then looks at the queue again (SynchronizationContext.java:87-106).
// Documented guarantees: "Ordering. Tasks are run in the same order as they are submitted via execute and
// executeLater", "Serialization. Tasks are run in sequence and establish a happens-before relationship
// between them".
import io.grpc.SynchronizationContext
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** The tasks of these tests do not throw; if one did, the test must not swallow it. */
class RethrowingHandler : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(t: Thread, e: Throwable) {
        throw IllegalStateException("task threw", e)
    }
}

class SynchronizationContextLitmusTest {
    /** Two threads submit one task each: both run, one after the other, the second sees the first one's writes. */
    private fun twoExecutes(model: Model): Exploration<Int> = explore(model, invocations = 8_000) {
        val log = PlainLog()
        val context = SynchronizationContext(RethrowingHandler())
        val t1 = thread { context.execute(Append(log, 1)) }
        val t2 = thread { context.execute(Append(log, 2)) }
        t1.join(); t2.join()
        log.encode()
    }

    /**
     * A task queued by executeLater, then one thread calls execute and another only drains: the queued task
     * runs before the executed one ("this method will trigger them to be run before the given task"), and
     * neither is left behind whichever thread ends up draining.
     */
    private fun laterDrainExecute(model: Model): Exploration<Int> = explore(model, invocations = 8_000) {
        val log = PlainLog()
        val context = SynchronizationContext(RethrowingHandler())
        context.executeLater(Append(log, 1))
        val t1 = thread { context.execute(Append(log, 2)) }
        val t2 = thread { context.drain() }
        t1.join(); t2.join()
        log.encode()
    }

    /** Three tasks, two of them submitted by the same thread: task 1 runs before task 2. Bounded, not exhaustive. */
    private fun orderedExecutes(model: Model): Exploration<Int> = explore(model, invocations = 3_000) {
        val log = PlainLog()
        val context = SynchronizationContext(RethrowingHandler())
        val t1 = thread { context.execute(Append(log, 1)); context.execute(Append(log, 2)) }
        val t2 = thread { context.execute(Append(log, 3)) }
        t1.join(); t2.join()
        log.encode()
    }

    private fun verify(name: String, e: Exploration<Int>, allowed: Set<Int>) {
        println("== $name: allowed outcomes $allowed")
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$name: deadlock, failure or exception" }
        check(allowed.containsAll(e.distinctValues)) { "$name: outcomes ${e.distinctValues}, allowed $allowed" }
    }

    private fun runAll(model: Model) {
        // Load and initialise the classes once, outside the model checker.
        val context = SynchronizationContext(RethrowingHandler())
        context.executeLater(Append(PlainLog(), 1))
        context.execute(Append(PlainLog(), 2))
        context.drain()

        verify("twoExecutes", twoExecutes(model), setOf(12, 21))
        verify("laterDrainExecute", laterDrainExecute(model), setOf(12))
        verify("orderedExecutes", orderedExecutes(model), setOf(123, 132, 312))
    }

    @Test fun sc() { runAll(Model.SC) }
    @Test fun jmm() { runAll(Model.JMM) }
}

// pekko-actor_2.13 2.0.0 — org.apache.pekko.util.SerializedSuspendableExecutionContext: "guaranteed serial
// execution of tasks submitted to it" (SerializedSuspendableExecutionContext.scala:37-38), built from an
// AbstractNodeQueue and a flag-then-check protocol: a submitter adds its task and then, if `isEmpty()` (an acquire
// read of the release-written tail, then a volatile read of the head) says the queue is not empty, tries to switch
// the state Off -> On; the running thread switches the state On -> Off and then looks at the queue again (`attach`).
// In Pekko 2.0 the submitter's read of the tail is `getAcquire` (Akka 2.8.8: getObjectVolatile).
import org.apache.pekko.util.SerializedSuspendableExecutionContext
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import scala.concurrent.ExecutionContext
import kotlin.concurrent.thread

/** Underlying context that runs a submitted Runnable on the submitting thread, like `ExecutionContext.parasitic`. */
class CallerRunsContext : ExecutionContext {
    override fun execute(runnable: Runnable) = runnable.run()
    override fun reportFailure(cause: Throwable) { throw cause }
}

class PlainCounter { @JvmField var n = 0 }

/** A task that relies on the serial execution: an unsynchronized increment of a plain field. */
class Increment(private val counter: PlainCounter) : Runnable {
    override fun run() { counter.n = counter.n + 1 }
}

/**
 * Two threads submit one task each. Whoever wins the Off -> On switch runs tasks on its own thread, so the
 * consumer role of the queue may pass from one thread to the other.
 * Expected: both tasks run, one after the other, and the second sees the first one's write — the counter is 2.
 * 1 would be a lost update (tasks not serialized, or serialized without a happens-before edge),
 * 0 or 1 with a task never run would be a lost wakeup.
 */
class SerializedExecutionContextLitmusTest {
    private fun outcomes(model: Model): Exploration<Int> {
        // Load and initialise the classes once, outside the model checker.
        SerializedSuspendableExecutionContext(2, CallerRunsContext()).execute(Increment(PlainCounter()))
        val e = explore(model, invocations = 10_000) {
            val counter = PlainCounter()
            val context = SerializedSuspendableExecutionContext(2, CallerRunsContext())
            val t1 = thread { context.execute(Increment(counter)) }
            val t2 = thread { context.execute(Increment(counter)) }
            t1.join(); t2.join()
            counter.n
        }
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue(e.exceptions.isEmpty())
        return e
    }

    @Test fun sc() = assertEquals(setOf(2), outcomes(Model.SC).distinctValues)
    @Test fun jmm() = assertEquals(setOf(2), outcomes(Model.JMM).distinctValues)
}

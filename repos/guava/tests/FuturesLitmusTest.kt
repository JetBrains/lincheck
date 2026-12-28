// Guava 33.8.0-jre — litmus-style checks of AbstractFuture (through SettableFuture) and
// Futures.inCompletionOrder: the outcome set of a small program is explored and compared with the outcomes
// the documentation allows. See FuturesTest.kt for the racing accesses these programs exercise.
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Outcome sets of three small programs, explored exhaustively when the budget allows. */
class FuturesLitmusTest {
    /** Two threads block in get() while the main thread completes the future: nobody may be left parked. */
    private fun waiters(model: Model): Exploration<String> = explore(model) {
        val f = SettableFuture.create<Int>()
        var r1 = -1
        var r2 = -1
        val t1 = thread { r1 = f.get() }
        val t2 = thread { r2 = f.get() }
        f.set(1)
        t1.join(); t2.join()
        "r1=$r1 r2=$r2"
    }

    /** Two threads add a listener while the main thread completes the future: each listener runs exactly once. */
    private fun listeners(model: Model): Exploration<String> = explore(model) {
        val f = SettableFuture.create<Int>()
        val ran = AtomicInteger()
        val t1 = thread { f.addListener({ ran.incrementAndGet() }, MoreExecutors.directExecutor()) }
        val t2 = thread { f.addListener({ ran.incrementAndGet() }, MoreExecutors.directExecutor()) }
        f.set(1)
        t1.join(); t2.join()
        "listeners=${ran.get()}"
    }

    /**
     * inCompletionOrder over two inputs: one thread cancels the first output while another completes input 0.
     * Either the cancellation loses (output 0 takes the value, nothing is cancelled), or it wins: then the
     * value goes to output 1 and, both outputs being complete with one cancelled, the remaining input must be
     * cancelled ("the remaining M input futures will be cancelled once N - M of the input futures complete").
     */
    private fun inCompletionOrder(model: Model): Exploration<String> = explore(model) {
        val in0 = SettableFuture.create<Int>()
        val in1 = SettableFuture.create<Int>()
        val out = Futures.inCompletionOrder(listOf(in0, in1))
        var cancelled = false
        val t1 = thread { cancelled = out[0].cancel(false) }
        val t2 = thread { in0.set(5) }
        t1.join(); t2.join()
        "cancel=$cancelled out0=${stateOf(out[0])} out1=${stateOf(out[1])} in1=${stateOf(in1)}"
    }

    private fun verifyAll(model: Model) {
        val problems = ArrayList<String>()
        fun verify(name: String, e: Exploration<String>, allowed: Set<String>) {
            println("== $name under $model")
            println(e)
            println(e.stats)
            if (!e.exhausted) println("NOTE: $name under $model was not explored exhaustively")
            if (e.failure != null) problems += "$name: the model checker reported a failure"
            if (e.exceptions.isNotEmpty()) problems += "$name: exceptions ${e.exceptions}"
            val unexpected = e.distinctValues - allowed
            if (unexpected.isNotEmpty()) problems += "$name: unexpected outcomes $unexpected"
        }
        verify("waiters", waiters(model), setOf("r1=1 r2=1"))
        verify("listeners", listeners(model), setOf("listeners=2"))
        verify(
            "inCompletionOrder", inCompletionOrder(model),
            setOf(
                "cancel=false out0=value=5 out1=pending in1=pending",
                "cancel=true out0=cancelled out1=value=5 in1=cancelled",
            )
        )
        check(problems.isEmpty()) { problems.joinToString("\n") }
    }

    @Test fun sc() = verifyAll(Model.SC)
    @Test fun jmm() = verifyAll(Model.JMM)
}

/**
 * A waiter that is interrupted removes its node from the waiter stack (AbstractFutureState.removeWaiter)
 * while the future is completed: the other waiter must still be woken up and see the value.
 */
class SettableFutureInterruptLitmusTest {
    private fun run(model: Model): Exploration<String> = explore(model) {
        val f = SettableFuture.create<Int>()
        var r1 = -1
        var r2 = -1
        val t1 = thread { r1 = try { f.get() } catch (e: InterruptedException) { -2 } }
        val t2 = thread { r2 = f.get() }
        t1.interrupt()
        f.set(1)
        t1.join(); t2.join()
        "r1=$r1 r2=$r2"
    }

    private fun verify(model: Model) {
        val e = run(model)
        println(e)
        println(e.stats)
        if (!e.exhausted) println("NOTE: not explored exhaustively under $model")
        check(e.failure == null) { "the model checker reported a failure" }
        check(e.exceptions.isEmpty()) { "exceptions: ${e.exceptions}" }
        val unexpected = e.distinctValues - setOf("r1=1 r2=1", "r1=-2 r2=1")
        check(unexpected.isEmpty()) { "unexpected outcomes $unexpected" }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}

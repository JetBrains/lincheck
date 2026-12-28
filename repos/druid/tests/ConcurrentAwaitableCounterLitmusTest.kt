// Apache Druid, druid-processing 37.0.0 — the scenario of ConcurrentAwaitableCounterTest as a litmus program:
// a second thread waits for the first increment and then makes the second one, the first thread makes the
// first increment and then waits for the second one. The runner explores every execution the model allows;
// a deadlock is reported as a failure, with its execution graph.
import org.apache.druid.concurrent.ConcurrentAwaitableCounter
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

fun awaitableCounterProgram(): String {
    val counter = ConcurrentAwaitableCounter()
    val waiter = kotlin.concurrent.thread {
        counter.awaitCount(1L)
        counter.increment()
    }
    counter.increment()
    counter.awaitCount(2L)
    waiter.join()
    return "both returned"
}

class ConcurrentAwaitableCounterLitmusTest {
    private fun verify(model: Model) {
        val e = explore(model) { awaitableCounterProgram() }
        println("== awaitCount(1); increment() against increment(); awaitCount(2) under $model")
        println(e)
        println(e.stats)
        println("HUNT_PART awaitCount $model outcomes=${e.distinctValues.sorted()} exhausted=${e.exhausted} failure=${e.failure != null}")
        check(e.failure == null) { "the model checker reported a failure (a deadlock means a waiter was never released)" }
        check(e.exceptions.isEmpty()) { "exceptions" }
        check(e.exhausted) { "not exhausted" }
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** The same scenario under the mature model checker (interleavings over real memory). */
    @Test fun classic() = ConcurrentAwaitableCounterTest().classic()

    companion object {
        init {
            warmUpAwaitableCounter()
        }
    }
}

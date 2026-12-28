// Apache Druid, druid-processing 37.0.0 (ConcurrentAwaitableCounter.java is byte-identical in 39.0.0 and on
// master) — org.apache.druid.concurrent.ConcurrentAwaitableCounter, a counter on AbstractQueuedLongSynchronizer.
//
// awaitCount(n): "Await until the increment is called on this counter object the specified number of times from
// the creation of this counter object." (ConcurrentAwaitableCounter.java:89-92)
//
// Every waiter queues in the synchronizer with the count it has just read as its acquire argument
// (sync.acquireSharedInterruptibly(currentCount), line 98) and is released when the count has moved past that
// value (tryAcquireShared, lines 55-59). The synchronizer's queue is FIFO: only its first waiter re-checks.
// Suspicion: a waiter that read an older count can queue behind a waiter that read a newer one, and then it
// sleeps although the count it waits for has been reached.
//
// Scenario: one thread waits for the first increment and then makes the second one; the other thread makes the
// first increment and then waits for the second one. Each wait is for an increment the other thread makes
// unconditionally or after its own wait has ended, so with a counter that works as documented both always return.
import org.apache.druid.concurrent.ConcurrentAwaitableCounter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Runs the blocking and the non-blocking path of awaitCount once on real threads: loads every class involved. */
fun warmUpAwaitableCounter() {
    val counter = ConcurrentAwaitableCounter()
    val waiter = kotlin.concurrent.thread { counter.awaitCount(1L) }
    var polls = 0
    while (waiter.state != Thread.State.WAITING && polls < 5_000_000) {
        polls++
        Thread.yield()
    }
    counter.increment()
    waiter.join()
    counter.awaitCount(1L)
}

class ConcurrentAwaitableCounterTest {
    private val counter = ConcurrentAwaitableCounter()

    /** Waits until increment() has been called once, then calls it a second time. */
    @Operation fun awaitFirstThenIncrement() {
        counter.awaitCount(1L)
        counter.increment()
    }

    /** Calls increment() for the first time, then waits until it has been called twice. */
    @Operation fun incrementThenAwaitSecond() {
        counter.increment()
        counter.awaitCount(2L)
    }

    /**
     * Sequential specification: the operations return nothing, so every order is accepted;
     * the test only asks whether both operations return at all.
     * (The default specification, this class run sequentially, would block in awaitCount.)
     */
    class Spec {
        fun awaitFirstThenIncrement() {}
        fun incrementThenAwaitSecond() {}
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = Spec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(ConcurrentAwaitableCounterTest::awaitFirstThenIncrement) }
                    thread { actor(ConcurrentAwaitableCounterTest::incrementThenAwaitSecond) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            warmUpAwaitableCounter()
        }
    }
}

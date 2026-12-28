// SkyWalking OAP 10.1.0 — AtomicRangeInteger: a counter that cycles through [start, max),
// built on AtomicIntegerArray.incrementAndGet + compareAndSet (volatile accesses only).
import org.apache.skywalking.oap.server.library.datacarrier.common.AtomicRangeInteger
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

// Budget: under the experimental checker 3 threads x 2 operations (30 x 3000) did not finish within 420 s
// (classic: PASS in 17 s) and 2 threads x 3 operations (20 x 2000) not within 250 s.
// The cause: two threads at the wrap-around can make each other's compareAndSet fail again and again
// (each failed attempt increments the cell once more). The checker follows this ping-pong for a long time:
// one pair of racing increments already takes 502 invocations with executions of up to 1585 events before
// the exploration is exhausted (AtomicRangeIntegerLitmusTest); a scenario with several wrap-arounds multiplies that.
private fun rangeOptions() = LincheckSettings {
    modelChecking()
    scenarioGeneration {
        randomScenarios = 10
        invocationsPerScenario = 500
        threads = 2
        operationsPerThread = 2
        operationsBefore = 1
        operationsAfter = 1
    }
}

/** Range [0, 2): the counter wraps on every second increment, so the wrap-around CAS is exercised constantly. */
class AtomicRangeIntegerTest {
    private val counter = AtomicRangeInteger(0, 2)

    @Operation fun getAndIncrement(): Int = counter.getAndIncrement()

    @Test fun classic() = Lincheck.runConcurrentTest(rangeOptions(), this::class.java)
    @Test fun sc() = rangeOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = rangeOptions().model(Model.JMM).checkOrFail(this::class.java)
}

/** The same counter with the undocumented `get()` added: it reads the raw cell, also between increment and wrap. */
class AtomicRangeIntegerGetTest {
    private val counter = AtomicRangeInteger(0, 2)

    @Operation fun getAndIncrement(): Int = counter.getAndIncrement()
    @Operation fun get(): Int = counter.get()

    @Test fun classic() = Lincheck.runConcurrentTest(rangeOptions(), this::class.java)
    @Test fun sc() = rangeOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = rangeOptions().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Two threads increment a counter that stands on its last value, so both run into the wrap-around.
 * Outcome: "<result of thread 1> <result of thread 2> <final value>"; 1 and 0 must be handed out once each.
 */
class AtomicRangeIntegerLitmusTest {
    private fun run(model: Model): Exploration<String> = explore(model, invocations = 2000) {
        val counter = AtomicRangeInteger(0, 2)
        counter.getAndIncrement()
        var a = -1
        var b = -1
        val t1 = thread { a = counter.getAndIncrement() }
        val t2 = thread { b = counter.getAndIncrement() }
        t1.join(); t2.join()
        "$a $b ${counter.get()}"
    }

    private fun checkOutcomes(e: Exploration<String>) {
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue("exceptions: ${e.exceptions}", e.exceptions.isEmpty())
        assertEquals(setOf("1 0 1", "0 1 1"), e.distinctValues)
        assertTrue("not exhausted within 2000 executions", e.exhausted)
    }

    @Test fun sc() = checkOutcomes(run(Model.SC))
    @Test fun jmm() = checkOutcomes(run(Model.JMM))
}

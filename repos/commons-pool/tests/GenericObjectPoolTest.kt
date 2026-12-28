// commons-pool2 2.13.1 — GenericObjectPool: borrow / return / invalidate / addObject / clear / getNumIdle,
// checked for linearizability. Correct client usage: every borrowed object is handed to exactly one
// return or invalidate (the slot is emptied atomically before the call).
// maxTotal = 2, maxIdle = -1 (unlimited): the maxIdle check-then-act races are known upstream (POOL-413, POOL-426)
// and are kept out of this test.
import org.apache.commons.pool2.impl.GenericObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

@Param(name = "slot", gen = IntGen::class, conf = "0:1")
class GenericObjectPoolTest {
    companion object {
        init { warmUpPools() }
    }

    private val counter = LiveCounter(2)
    private val pool = GenericObjectPool(ResFactory(counter), poolConfig(maxTotal = 2, maxIdle = -1))
    private val slots = arrayOf(AtomicReference<Res?>(), AtomicReference<Res?>())

    @Operation
    fun borrow(@Param(name = "slot") s: Int): String = try {
        val r = pool.borrowObject()
        // Check before publishing the object: once it is in the slot, the other thread may invalidate it.
        val verdict = counter.check(r)
        slots[s].set(r)
        verdict
    } catch (e: Exception) {
        errorName(e)
    }

    @Operation
    fun ret(@Param(name = "slot") s: Int): String {
        val r = slots[s].getAndSet(null) ?: return "empty"
        return try { pool.returnObject(r); "ok" } catch (e: Exception) { errorName(e) }
    }

    @Operation
    fun invalidate(@Param(name = "slot") s: Int): String {
        val r = slots[s].getAndSet(null) ?: return "empty"
        return try { pool.invalidateObject(r); "ok" } catch (e: Exception) { errorName(e) }
    }

    @Operation
    fun addObject(): String = try { pool.addObject(); "ok" } catch (e: Exception) { errorName(e) }

    @Operation
    fun clear() = pool.clear()

    @Operation
    fun numIdle(): Int = pool.numIdle

    private fun options() = LincheckSettings {
        modelChecking {
            // Loops of more than 10 iterations outside the parallel part end the classic exploration after one
            // invocation (defect L24b); loops of more than 50 are reported as hangs (L32).
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

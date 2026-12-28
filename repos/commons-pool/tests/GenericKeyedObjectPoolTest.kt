// commons-pool2 2.13.1 — GenericKeyedObjectPool with one key: borrow / return / invalidate / addObject /
// clear(key) / getNumIdle, checked for linearizability. Correct client usage as in GenericObjectPoolTest:
// every borrowed object is handed to exactly one return or invalidate.
// maxTotal = maxTotalPerKey = 2 (create() then also runs its clearOldest() path), maxIdlePerKey = -1 (unlimited,
// keeping the known maxIdle check-then-act race of POOL-413 out of the test).
import org.apache.commons.pool2.impl.GenericKeyedObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

@Param(name = "slot", gen = IntGen::class, conf = "0:1")
class GenericKeyedObjectPoolTest {
    companion object {
        init { warmUpPools() }
    }

    private val counter = LiveCounter(2)
    private val key = Key(2)
    private val pool = GenericKeyedObjectPool(
        KeyedResFactory(counter), keyedPoolConfig(maxTotal = 2, maxTotalPerKey = 2, maxIdlePerKey = -1)
    )
    private val slots = arrayOf(AtomicReference<Res?>(), AtomicReference<Res?>())

    @Operation
    fun borrow(@Param(name = "slot") s: Int): String = try {
        val r = pool.borrowObject(key)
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
        return try { pool.returnObject(key, r); "ok" } catch (e: Exception) { errorName(e) }
    }

    @Operation
    fun invalidate(@Param(name = "slot") s: Int): String {
        val r = slots[s].getAndSet(null) ?: return "empty"
        return try { pool.invalidateObject(key, r); "ok" } catch (e: Exception) { errorName(e) }
    }

    @Operation
    fun addObject(): String = try { pool.addObject(key); "ok" } catch (e: Exception) { errorName(e) }

    @Operation
    fun clearKey() = pool.clear(key)

    // Per-key count: one deque size read; the pool-wide getNumIdle() sums over a stream of all keys.
    @Operation
    fun numIdle(): Int = pool.getNumIdle(key)

    private fun options() = LincheckSettings {
        modelChecking {
            // Loops of more than 10 iterations outside the parallel part end the classic exploration after one
            // invocation (defect L24b); loops of more than 50 are reported as hangs (L32).
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        // The first run (8 x 1000 invocations, 2 operations before) timed out after 240 s in its second scenario;
        // fewer invocations, and no minimization, so that a failure or hang is reported at once.
        invocationTimeoutMs = 20_000
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

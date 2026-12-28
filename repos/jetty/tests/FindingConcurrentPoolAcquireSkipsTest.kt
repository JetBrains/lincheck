// Jetty 12.1.16 — ConcurrentPool.acquire() returns null although an idle entry stays in the pool during the whole
// call: the scan walks the CopyOnWriteArrayList by index, and a concurrent remove() of an entry behind the cursor
// shifts the idle entry to an index the scan has already passed.
// Pool [e1 in use, e2 idle, e3 idle]; thread 1 acquires e2 and removes it, thread 2 acquires.
// Expected: thread 2 gets e2 or e3 (e3 is idle from start to end). Observed under `classic`: null.
// The `sc` and `jmm` methods cannot run this test: the event-structure checker mis-models
// AtomicBiInteger.compareAndSet(long, int, int) (see RESULT.md, tool gaps), so the initial part already hangs.
import org.eclipse.jetty.util.ConcurrentPool
import org.eclipse.jetty.util.Pool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingConcurrentPoolAcquireSkipsTest {
    private val pool = ConcurrentPool<Int>(ConcurrentPool.StrategyType.FIRST, 3)
    // Slot 0: the initial part and the post part; slot 1: thread 1; slot 2: thread 2.
    private val held = arrayOfNulls<Pool.Entry<Int>>(3)

    init {
        for (v in 1..3) check(pool.reserve()!!.enable(v, false))
    }

    /** Acquires an entry into [slot] and returns its pooled object; null if none was acquired. */
    @Operation fun acquire(slot: Int): Int? {
        check(held[slot] == null)
        val entry = pool.acquire() ?: return null
        held[slot] = entry
        return entry.pooled
    }

    /** Removes the entry held in [slot] from the pool. */
    @Operation fun remove(slot: Int): Boolean? {
        val entry = held[slot] ?: return null
        held[slot] = null
        return entry.remove()
    }

    @Operation fun size(): Int = pool.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            addCustomScenario {
                initial { actor(FindingConcurrentPoolAcquireSkipsTest::acquire, 0) }
                parallel {
                    thread {
                        actor(FindingConcurrentPoolAcquireSkipsTest::acquire, 1)
                        actor(FindingConcurrentPoolAcquireSkipsTest::remove, 1)
                    }
                    thread { actor(FindingConcurrentPoolAcquireSkipsTest::acquire, 2) }
                }
                post { actor(FindingConcurrentPoolAcquireSkipsTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ConcurrentPool<Int>(ConcurrentPool.StrategyType.FIRST, 2)
            check(warm.reserve()!!.enable(1, false))
            val e = warm.acquire()!!
            check(e.pooled == 1 && e.release())
            check(warm.acquire()!!.remove() && warm.size() == 0)
        }
    }
}

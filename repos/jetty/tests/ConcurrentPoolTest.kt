// Jetty 12.1.16 — ConcurrentPool (FIRST strategy, max 3 entries), the connection pool of the Jetty client.
// Each entry's state is an AtomicBiInteger (removed/terminated flag, multiplex count); the pooled object is a
// plain field written by enable() before the CAS that makes the entry idle ("not volatile as it is set once and
// then never changed. Other threads accessing must check the state field above first"). Holder.acquired() spins
// until the releasing thread has run Holder.released() (the 1 -> 0 / 0 -> 1 race described in Holder's Javadoc).
//
// Version 2. Version 1 (logs out/logs/ConcurrentPoolTest.v1.*.log) had composite operations (acquire then release
// in one operation), whose intermediate state another thread can legitimately observe: a wrong test.
// Now every operation is one pool call. An acquired entry is kept in a slot; every slot is used by one thread of
// a scenario only (the initial and post parts run before and after all threads), so the slots need no
// synchronization. The results say whether an entry was acquired and whether its pooled object was visible, not
// which entry: the entries are interchangeable (multiplex 1 each), and FIRST only "favours the early entries".
// Only custom scenarios: random ones would share slots between threads.
import org.eclipse.jetty.util.ConcurrentPool
import org.eclipse.jetty.util.Pool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentPoolTest {
    private val pool = ConcurrentPool<Int>(ConcurrentPool.StrategyType.FIRST, 3)
    // Also keeps the acquired entries strongly reachable: the pool itself holds acquired entries only weakly.
    private val held = arrayOfNulls<Pool.Entry<Int>>(6)

    init {
        for (v in 1..2) check(pool.reserve()!!.enable(v, false))
    }

    /** Reserves a third entry and enables it with pooled object 3 (idle, available to other threads). */
    @Operation fun create(): Boolean {
        val entry = pool.reserve() ?: return false
        return entry.enable(3, false)
    }

    /** Acquires an entry into [slot]; null if none was acquired. */
    @Operation fun acquire(slot: Int): String? {
        check(held[slot] == null)
        val entry = pool.acquire() ?: return null
        held[slot] = entry
        return if (entry.pooled == null) "pooled=null" else "ok"
    }

    /** Releases the entry held in [slot]; null if the slot is empty. */
    @Operation fun release(slot: Int): Boolean? {
        val entry = held[slot] ?: return null
        held[slot] = null
        return entry.release()
    }

    /** Removes the entry held in [slot] from the pool; null if the slot is empty. */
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
            // 1. Publication of the plain `pooled` field: a new entry is enabled while another thread scans the
            //    pool, whose two old entries are in use.
            addCustomScenario {
                initial { actor(ConcurrentPoolTest::acquire, 3); actor(ConcurrentPoolTest::acquire, 4) }
                parallel {
                    thread { actor(ConcurrentPoolTest::create) }
                    thread { actor(ConcurrentPoolTest::acquire, 2) }
                }
                post { actor(ConcurrentPoolTest::acquire, 5) }
            }
            // 2. Release (multiplex 1 -> 0, then Holder.released()) races an acquire (0 -> 1, Holder.acquired()).
            addCustomScenario {
                initial { actor(ConcurrentPoolTest::acquire, 3) }
                parallel {
                    thread { actor(ConcurrentPoolTest::acquire, 1); actor(ConcurrentPoolTest::release, 1) }
                    thread { actor(ConcurrentPoolTest::acquire, 2); actor(ConcurrentPoolTest::release, 2) }
                }
                post { actor(ConcurrentPoolTest::acquire, 4); actor(ConcurrentPoolTest::acquire, 5) }
            }
            // 3. An entry is removed (CopyOnWriteArrayList.remove) while another thread scans by index.
            addCustomScenario {
                initial { actor(ConcurrentPoolTest::create); actor(ConcurrentPoolTest::acquire, 3) }
                parallel {
                    thread { actor(ConcurrentPoolTest::acquire, 1); actor(ConcurrentPoolTest::remove, 1) }
                    thread { actor(ConcurrentPoolTest::acquire, 2) }
                }
                post { actor(ConcurrentPoolTest::size); actor(ConcurrentPoolTest::acquire, 4) }
            }
            // 4. (Last, a probe of the scan.) Entries e1, e2, e3: e1 and e3 in use, e2 idle throughout. e1 is
            //    removed while acquire() scans by index: the scan may step from e1 to e3 over the shifted e2.
            addCustomScenario {
                initial {
                    actor(ConcurrentPoolTest::create)
                    actor(ConcurrentPoolTest::acquire, 1)
                    actor(ConcurrentPoolTest::acquire, 4)
                    actor(ConcurrentPoolTest::acquire, 5)
                    actor(ConcurrentPoolTest::release, 4)
                }
                parallel {
                    thread { actor(ConcurrentPoolTest::remove, 1) }
                    thread { actor(ConcurrentPoolTest::acquire, 2) }
                }
                post { actor(ConcurrentPoolTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the pool classes, AtomicBiInteger and the SLF4J logger once, outside the checker.
        init {
            val warm = ConcurrentPool<Int>(ConcurrentPool.StrategyType.FIRST, 2)
            check(warm.reserve()!!.enable(1, false))
            val e = warm.acquire()!!
            check(e.pooled == 1 && e.release())
            check(warm.acquire()!!.remove() && warm.size() == 0)
        }
    }
}

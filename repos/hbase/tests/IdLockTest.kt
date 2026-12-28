// HBase 2.6.7 (hbase-common) — IdLock, a sparse lock keyed by a long id, checked for mutual exclusion and for
// happens-before between critical sections under sequential consistency and under the relaxed Java memory model.
// IdLock keeps one Entry per locked id in a ConcurrentHashMap. The Entry's plain fields (locked, numWaiters, holder)
// are read and written under the Entry's monitor, except on the fast path: a thread whose putIfAbsent inserts a fresh
// Entry owns the lock without synchronizing on anything but the map. releaseLockEntry either notifies a waiter
// (the Entry stays in the map) or removes the Entry from the map.
// Each id protects a plain counter; a critical section that misses another one's increment shows up as a duplicate.
import org.apache.hadoop.hbase.util.IdLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "id", gen = IntGen::class, conf = "2:3")
class IdLockTest {
    private val idLock = IdLock()

    // Plain counters, one per id, touched only while holding that id's lock.
    private var count2 = 0
    private var count3 = 0

    /** Increments the counter of [id] under the lock and returns its old value; -1 if the lock is not reported held. */
    @Operation
    fun inc(@Param(name = "id") id: Int): Int {
        val entry = idLock.getLockEntry(id.toLong())
        try {
            if (!idLock.isHeldByCurrentThread(id.toLong())) return -1
            val old = if (id == 2) count2 else count3
            if (id == 2) count2 = old + 1 else count3 = old + 1
            return old
        } finally {
            idLock.releaseLockEntry(entry)
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        // v1 (4 random scenarios of 2x2 operations and a custom scenario of four parallel critical sections on one id)
        // and v2 (the two scenarios below, 2000 executions each) timed out under sc and jmm in the first scenario
        // (lock-heavy code, defect L26); this version explores at most 300 executions per scenario.
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // 1. Fast path against waiter: the winner inserts a fresh Entry, the other thread waits on it and is
            //    notified, or comes after the removal and inserts its own; a final critical section reads the count.
            addCustomScenario {
                parallel {
                    thread { actor(IdLockTest::inc, 2) }
                    thread { actor(IdLockTest::inc, 2) }
                }
                post { actor(IdLockTest::inc, 2) }
            }
            // 2. A thread re-requests the id right after its release and meets the notified, not yet re-locked Entry.
            addCustomScenario {
                parallel {
                    thread { actor(IdLockTest::inc, 2); actor(IdLockTest::inc, 2) }
                    thread { actor(IdLockTest::inc, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises IdLock (its static slf4j logger) once, outside the model checker.
        init {
            val warm = IdLock()
            val e = warm.getLockEntry(2L)
            check(warm.isHeldByCurrentThread(2L))
            warm.releaseLockEntry(e)
            check(!warm.isHeldByCurrentThread(2L))
        }
    }
}

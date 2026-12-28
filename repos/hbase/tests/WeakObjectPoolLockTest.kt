// HBase 2.6.7 (hbase-common) — KeyLocker's locking rebuilt on its WeakObjectPool, checked for mutual exclusion and
// happens-before between critical sections under sequential consistency and under the relaxed Java memory model.
// KeyLockerTest cannot be explored deterministically: ObjectPool.get discards the lock of a thread that loses the
// putIfAbsent race, a GC clears and enqueues its WeakReference, and purge() then takes another path on replay.
// Here the factory keeps every lock it creates strongly reachable, so no reference is ever enqueued.
// inc() is KeyLocker.acquireLock (purge, get, lock) followed by a critical section on a plain per-key counter.
import org.apache.hadoop.hbase.util.ObjectPool
import org.apache.hadoop.hbase.util.WeakObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

/** Creates locks like KeyLocker's factory and keeps all of them reachable. */
private class RecordingLockFactory : ObjectPool.ObjectFactory<Int, ReentrantLock> {
    private val created = ArrayList<ReentrantLock>()
    override fun createObject(key: Int): ReentrantLock {
        val lock = ReentrantLock()
        synchronized(created) { created.add(lock) }
        return lock
    }
}

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class WeakObjectPoolLockTest {
    private val pool = WeakObjectPool(RecordingLockFactory(), 16)

    // Plain counters, one per key, touched only while holding that key's lock.
    private var count2 = 0
    private var count3 = 0

    /** Increments the counter of [k] under its pooled lock and returns the old value. */
    @Operation
    fun inc(@Param(name = "key") k: Int): Int {
        pool.purge()
        val lock = pool.get(k)
        lock.lock()
        try {
            val old = if (k == 2) count2 else count3
            if (k == 2) count2 = old + 1 else count3 = old + 1
            return old
        } finally {
            lock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        // KeyLockerTest spent 60-100 s in its first scenario before the GC divergence: lock-heavy code is slow under
        // sc and jmm (defect L26), so this test explores at most 300 executions per scenario.
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // 1. Both threads create the lock of a key that is not in the pool yet; one putIfAbsent loses and must
            //    use the winner's lock. A final critical section reads the count.
            addCustomScenario {
                parallel {
                    thread { actor(WeakObjectPoolLockTest::inc, 2) }
                    thread { actor(WeakObjectPoolLockTest::inc, 2) }
                }
                post { actor(WeakObjectPoolLockTest::inc, 2) }
            }
            // 2. A second critical section of the same thread against the other thread's first one.
            addCustomScenario {
                parallel {
                    thread { actor(WeakObjectPoolLockTest::inc, 2); actor(WeakObjectPoolLockTest::inc, 2) }
                    thread { actor(WeakObjectPoolLockTest::inc, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the pool classes once, outside the model checker.
        init {
            val warm = WeakObjectPool(RecordingLockFactory(), 16)
            warm.purge()
            val l = warm.get(2)
            check(warm.get(2) === l && warm.size() == 1)
        }
    }
}

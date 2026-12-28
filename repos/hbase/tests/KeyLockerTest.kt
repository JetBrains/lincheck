// HBase 2.6.7 (hbase-common) — KeyLocker, a map of ReentrantLocks per key kept in a WeakObjectPool
// (ConcurrentHashMap of WeakReferences), checked for mutual exclusion and happens-before between critical sections
// under sequential consistency and under the relaxed Java memory model.
// Two threads that ask for the same key must get the same lock object from the pool (ObjectPool.get: get, create,
// putIfAbsent). The pool's weak references make it GC-dependent: the test keeps every lock it gets strongly
// reachable, so no reference is cleared during a run and purge() never finds anything to remove.
import org.apache.hadoop.hbase.util.KeyLocker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class KeyLockerTest {
    private val locker = KeyLocker<Int>()

    // Plain counters, one per key, touched only while holding that key's lock.
    private var count2 = 0
    private var count3 = 0

    // Strong references to the pooled locks (written under the lock they hold), so that GC cannot clear them.
    private var lock2: ReentrantLock? = null
    private var lock3: ReentrantLock? = null

    /** Increments the counter of [k] under its lock and returns the old value; -1 if the returned lock is not held. */
    @Operation
    fun inc(@Param(name = "key") k: Int): Int {
        val lock = locker.acquireLock(k)
        try {
            if (!lock.isHeldByCurrentThread) return -1
            return if (k == 2) {
                lock2 = lock
                val old = count2
                count2 = old + 1
                old
            } else {
                lock3 = lock
                val old = count3
                count3 = old + 1
                old
            }
        } finally {
            lock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            // Both threads create the lock of a key that is not in the pool yet; one putIfAbsent loses.
            addCustomScenario {
                parallel {
                    thread { actor(KeyLockerTest::inc, 2); actor(KeyLockerTest::inc, 3) }
                    thread { actor(KeyLockerTest::inc, 2); actor(KeyLockerTest::inc, 3) }
                }
                post { actor(KeyLockerTest::inc, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises KeyLocker and the pool classes once, outside the model checker.
        init {
            val warm = KeyLocker<Int>()
            val l = warm.acquireLock(2)
            check(l.isHeldByCurrentThread && warm.acquireLock(2) === l)
            l.unlock(); l.unlock()
        }
    }
}

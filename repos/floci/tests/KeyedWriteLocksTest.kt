// floci-io/floci @ 03a5a48 — io.floci.aws.core.common.concurrent.KeyedWriteLocks: one reference-counted
// Semaphore(1) per key in a ConcurrentHashMap; entries are created and collected inside compute() (lines 248-265).
// "writers of the same key exclude one another" (line 5), and "a writer may release the lock from a different
// thread than it took it on" (lines 7-8). Used by EcrService for repository and lifecycle-policy writes.
import io.floci.aws.core.common.concurrent.KeyedWriteLocks
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class KeyedWriteLocksTest {
    private val locks = KeyedWriteLocks<Int>()

    // Written only while holding the key's lock: a lost increment means two holders at once.
    private val counts = IntArray(4)

    /** A writer's critical section with the blocking acquire: returns the count it saw. */
    @Operation
    fun critical(key: Int): Int {
        locks.acquire(key)
        val seen = counts[key]
        counts[key] = seen + 1
        locks.release(key)
        return seen
    }

    /** The non-blocking variant: -1 when another writer holds the key. */
    @Operation
    fun tryCritical(key: Int): Int {
        if (!locks.tryAcquire(key)) return -1
        val seen = counts[key]
        counts[key] = seen + 1
        locks.release(key)
        return seen
    }

    /** Takes the key's lock and keeps it across operations (used only against [tryCritical], never [critical]). */
    @Operation
    fun hold(key: Int) {
        locks.acquire(key)
    }

    /** Releases a lock taken by [hold], possibly on another thread. */
    @Operation
    fun unhold(key: Int) {
        locks.release(key)
    }

    /** The entries still counting participants: 0 once every writer has left (lines 182-190). */
    @Operation
    fun entries(): Int = locks.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            minimizeFailedScenario = false
            // Two writers of key 2 and one of key 3 with the blocking acquire; entries are created and collected
            // between the operations, so a late arrival can meet an entry that is being removed.
            addCustomScenario {
                parallel {
                    thread { actor(KeyedWriteLocksTest::critical, 2); actor(KeyedWriteLocksTest::critical, 2) }
                    thread { actor(KeyedWriteLocksTest::critical, 2); actor(KeyedWriteLocksTest::critical, 3) }
                }
                post { actor(KeyedWriteLocksTest::entries) }
            }
            // A holder across operations against a non-blocking writer: tryAcquire may fail only while the key is held.
            addCustomScenario {
                parallel {
                    thread { actor(KeyedWriteLocksTest::hold, 2); actor(KeyedWriteLocksTest::unhold, 2) }
                    thread { actor(KeyedWriteLocksTest::tryCritical, 2); actor(KeyedWriteLocksTest::tryCritical, 2) }
                }
                post { actor(KeyedWriteLocksTest::entries) }
            }
            // The lock is taken by the initial thread and released by another one (EcrService's hand-over).
            addCustomScenario {
                initial { actor(KeyedWriteLocksTest::hold, 2) }
                parallel {
                    thread { actor(KeyedWriteLocksTest::unhold, 2) }
                    thread { actor(KeyedWriteLocksTest::tryCritical, 2); actor(KeyedWriteLocksTest::tryCritical, 2) }
                }
                post { actor(KeyedWriteLocksTest::tryCritical, 2); actor(KeyedWriteLocksTest::entries) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

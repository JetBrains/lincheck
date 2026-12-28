// HBase 2.6.7 (hbase-common) — IdLock.isHeldByCurrentThread returns true for a thread that has already released
// the id. releaseLockEntry clears `locked` but not `holder`, and keeps the Entry in the map when a waiter is to be
// notified; isHeldByCurrentThread compares `holder` with the current thread and never looks at `locked`.
// One thread locks and releases id 2 while the other waits for it, then asks whether it still holds id 2.
import org.apache.hadoop.hbase.util.IdLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingIdLockStaleHolderTest {
    private val idLock = IdLock()

    /** Acquires and releases the lock of id 2. */
    @Operation
    fun lockUnlock() {
        val entry = idLock.getLockEntry(2L)
        idLock.releaseLockEntry(entry)
    }

    /** Between operations no thread holds any id, so this must be false. */
    @Operation
    fun held(): Boolean = idLock.isHeldByCurrentThread(2L)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingIdLockStaleHolderTest::lockUnlock); actor(FindingIdLockStaleHolderTest::held) }
                    thread { actor(FindingIdLockStaleHolderTest::lockUnlock) }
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
            warm.releaseLockEntry(warm.getLockEntry(2L))
            check(!warm.isHeldByCurrentThread(2L))
        }
    }
}

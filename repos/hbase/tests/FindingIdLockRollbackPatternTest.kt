// Verifier's reproducer for F1 in HBase's own caller of IdLock.isHeldByCurrentThread, ProcedureExecutor
// (hbase-procedure, rel/2.6.7; the class is not in sources/). getLockEntryForRollback is a copy of
// ProcedureExecutor.java:1511-1529. rollbackTwoSteps is executeNormalRollback (lines 1577-1628) for a procedure with two
// steps on the rollback stack whose execution lock the worker does not hold; forceUpdate is forceUpdateProcedure
// (lines 280-310), run by the force update thread. Both modify the procedure's state only under its execution lock;
// a plain counter stands for that state, so a lost increment means two threads were inside at the same time.
import org.apache.hadoop.hbase.util.IdLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingIdLockRollbackPatternTest {
    private val procExecutionLock = IdLock()

    // State of procedure 2, guarded by its execution lock.
    private var procState = 0

    // ProcedureExecutor.getLockEntryForRollback: null means "the current thread already holds the lock".
    private fun getLockEntryForRollback(procId: Long): IdLock.Entry? {
        if (!procExecutionLock.isHeldByCurrentThread(procId)) {
            return procExecutionLock.getLockEntry(procId)
        }
        return null
    }

    private fun rollbackStep() {
        val lockEntry = getLockEntryForRollback(2L)
        try {
            val v = procState
            procState = v + 1
        } finally {
            if (lockEntry != null) procExecutionLock.releaseLockEntry(lockEntry)
        }
    }

    /** PE worker: rolls back two steps of procedure 2. */
    @Operation
    fun rollbackTwoSteps() {
        rollbackStep()
        rollbackStep()
    }

    /** Force update thread: persists procedure 2 under its execution lock. */
    @Operation
    fun forceUpdate() {
        val lockEntry = procExecutionLock.getLockEntry(2L)
        try {
            val v = procState
            procState = v + 1
        } finally {
            procExecutionLock.releaseLockEntry(lockEntry)
        }
    }

    /** Critical sections that took effect: 3 in every sequential order. */
    @Operation
    fun state(): Int = procState

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingIdLockRollbackPatternTest::rollbackTwoSteps) }
                    thread { actor(FindingIdLockRollbackPatternTest::forceUpdate) }
                }
                post { actor(FindingIdLockRollbackPatternTest::state) }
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

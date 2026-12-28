// OrientDB 3.2.58 — com.orientechnologies.common.concur.lock.OReadersWriterSpinLock, the readers-writer lock
// of the write cache's file table (OWOWCache filesLock) and of OPartitionedLockManager(useSpinLock = true).
// A reader announces itself in a LongAdder and then checks the `locked` flag of the writer queue's tail node
// (OReadersWriterSpinLock.java:130-133); a writer sets its node's flag, swaps it into `tail`, waits for its
// predecessor and then spins until the LongAdder sums to zero (lines 179-193): a "set my flag, check yours"
// protocol. Every critical section below writes two plain fields; a reader that sees them differ, or two
// writers that read the same value, would mean the lock failed to exclude or to publish.
import com.orientechnologies.common.concur.lock.OReadersWriterSpinLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class OReadersWriterSpinLockTest {
    private val lock = OReadersWriterSpinLock()
    private var x = 0
    private var y = 0

    /** Increments both fields under the write lock and returns the value seen before. */
    @Operation
    fun write(): Int {
        lock.acquireWriteLock()
        try {
            val seen = x
            x = seen + 1
            y = seen + 1
            return seen
        } finally {
            lock.releaseWriteLock()
        }
    }

    /** Reads both fields under the read lock: their common value, or -1 if they differ. */
    @Operation
    fun read(): Int {
        lock.acquireReadLock()
        try {
            val a = x
            val b = y
            return if (a == b) a else -1
        } finally {
            lock.releaseReadLock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 2
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            // A writer against a reader, after one completed write.
            addCustomScenario {
                initial { actor(OReadersWriterSpinLockTest::write) }
                parallel {
                    thread { actor(OReadersWriterSpinLockTest::write) }
                    thread { actor(OReadersWriterSpinLockTest::read) }
                }
                post { actor(OReadersWriterSpinLockTest::read) }
            }
            // Two writers, each reading afterwards.
            addCustomScenario {
                parallel {
                    thread { actor(OReadersWriterSpinLockTest::write); actor(OReadersWriterSpinLockTest::read) }
                    thread { actor(OReadersWriterSpinLockTest::write); actor(OReadersWriterSpinLockTest::read) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

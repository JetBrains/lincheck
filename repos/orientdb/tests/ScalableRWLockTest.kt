// OrientDB 3.2.58 — com.orientechnologies.common.concur.lock.ScalableRWLock (Ramalhete/Correia), used for the
// compaction lock of AtomicOperationsTable and the WAL's segment lock. A reader sets its own AtomicInteger state
// to READING and then checks StampedLock.isWriteLocked() (ScalableRWLock.java:273-276); a writer takes the
// StampedLock and then waits until every reader state it knows of is NOT_READING (lines 322-343), with a cached
// array of reader states invalidated by new readers (lines 244-251, 327-335).
// Every critical section below writes two plain fields; a reader that sees them differ, or two writers that
// read the same value, would mean the lock failed to exclude or to publish.
import com.orientechnologies.common.concur.lock.ScalableRWLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ScalableRWLockTest {
    private val lock = ScalableRWLock()
    private var x = 0
    private var y = 0

    /** Increments both fields under the write lock and returns the value seen before. */
    @Operation
    fun write(): Int {
        lock.exclusiveLock()
        try {
            val seen = x
            x = seen + 1
            y = seen + 1
            return seen
        } finally {
            lock.exclusiveUnlock()
        }
    }

    /** Reads both fields under the read lock: their common value, or -1 if they differ. */
    @Operation
    fun read(): Int {
        lock.sharedLock()
        try {
            val a = x
            val b = y
            return if (a == b) a else -1
        } finally {
            lock.sharedUnlock()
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
            // The writer caches the reader-state array in its first write; the reader registers its state
            // concurrently with the second write.
            addCustomScenario {
                initial { actor(ScalableRWLockTest::write) }
                parallel {
                    thread { actor(ScalableRWLockTest::write) }
                    thread { actor(ScalableRWLockTest::read) }
                }
                post { actor(ScalableRWLockTest::read) }
            }
            // A reader that has registered before, against a writer.
            addCustomScenario {
                initial { actor(ScalableRWLockTest::read); actor(ScalableRWLockTest::write) }
                parallel {
                    thread { actor(ScalableRWLockTest::read); actor(ScalableRWLockTest::write) }
                    thread { actor(ScalableRWLockTest::write); actor(ScalableRWLockTest::read) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

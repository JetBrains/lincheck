// Apache Spark 4.3.0 — org.apache.spark.storage.BlockInfoManager: per-block readers-writer locks of one block,
// built from a ConcurrentHashMap of wrappers, one shaded-Guava striped ReentrantLock + Condition per block id, and
// per-task ConcurrentHashMap bookkeeping. "The locking interface exposed by this class is readers-writer lock.
// Every lock acquisition is automatically associated with a running task ... This class is thread-safe."
// (BlockInfoManager.scala:159-163).
// Every scenario thread is its own task (thread id 0 = init part, 1..2 = parallel threads, 3 = post part), set as
// the thread-local TaskContext like Spark's BlockInfoManagerSuite does. The test keeps, per task, the lock that task
// holds and only makes calls the class's usage protocol allows: unlock/downgrade/remove only while holding the lock
// they need, and no re-entrant read locks. Only the non-blocking acquisitions are used (blocking ones cannot be run
// by the sequential specification); lockNewBlockForWriting with keepReadLock = false does not wait either.
// releaseAllLocksForTask is left out: it ends the task (its bookkeeping is removed, later calls of the task fail).
import org.apache.spark.storage.BlockId
import org.apache.spark.storage.BlockInfoManager
import org.apache.spark.storage.TestBlockId
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "task", gen = ThreadIdGen::class)
class BlockInfoManagerTest {
    private val bim = BlockInfoManager(false)
    private val block: BlockId = TestBlockId("block")
    private val tasks = arrayOf(Spark.taskContext(0), Spark.taskContext(1), Spark.taskContext(2), Spark.taskContext(3))
    private val held = IntArray(4)   // per task, used by that task's thread only: 0 nothing, 1 read lock, 2 write lock

    init {
        for (t in 0..3) bim.registerTask(t.toLong())
    }

    @Operation fun lockNewBlockForWriting(@Param(name = "task") t: Int): Boolean? {
        if (held[t] != 0) return null
        val created = Spark.withTask(tasks[t]) {
            bim.lockNewBlockForWriting(block, FindingBlockInfoRemovedBlockReadLockTest.newBlockInfo(), false)
        }
        if (created) held[t] = 2
        return created
    }

    @Operation fun lockForReading(@Param(name = "task") t: Int): Boolean? {
        if (held[t] != 0) return null
        val locked = Spark.withTask(tasks[t]) { bim.lockForReading(block, false).isDefined() }
        if (locked) held[t] = 1
        return locked
    }

    @Operation fun lockForWriting(@Param(name = "task") t: Int): Boolean? {
        if (held[t] != 0) return null
        val locked = Spark.withTask(tasks[t]) { bim.lockForWriting(block, false).isDefined() }
        if (locked) held[t] = 2
        return locked
    }

    @Operation fun unlock(@Param(name = "task") t: Int): Boolean? {
        if (held[t] == 0) return null
        Spark.withTask(tasks[t]) { bim.unlock(block, scala.Option.apply(null)) }
        held[t] = 0
        return true
    }

    @Operation fun downgradeLock(@Param(name = "task") t: Int): Boolean? {
        if (held[t] != 2) return null
        Spark.withTask(tasks[t]) { bim.downgradeLock(block) }
        held[t] = 1
        return true
    }

    @Operation fun removeBlock(@Param(name = "task") t: Int): Boolean? {
        if (held[t] != 2) return null
        Spark.withTask(tasks[t]) { bim.removeBlock(block) }
        held[t] = 0
        return true
    }

    /** Lock-free lookup ("without acquiring any locks"): does the block exist? */
    @Operation fun exists(): Boolean = bim.get(block).isDefined()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { FindingBlockInfoRemovedBlockReadLockTest.newBlockInfo() }   // runs that class's warm-up
    }
}

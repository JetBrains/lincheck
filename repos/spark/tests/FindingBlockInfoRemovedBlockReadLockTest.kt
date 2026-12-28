// Apache Spark 4.3.0 — org.apache.spark.storage.BlockInfoManager: a reader that runs while the writer removes the
// block gets a read lock on the removed block.
// acquireLock() looks the block's wrapper up in the ConcurrentHashMap (BlockInfoManager.scala:300) and only then
// takes the wrapper's lock (line 304); it never checks that the wrapper is still in the map. removeBlock() removes
// the wrapper and resets the BlockInfo to "unlocked" under that lock (lines 641-647). A reader that looked the
// wrapper up before the removal and locks it afterwards sees writerTask == NO_WRITER and takes a read lock on the
// orphaned BlockInfo (lines 356-359): lockForReading() returns Some although the block no longer exists.
// Contract: "@return None if the block did not exist or was removed (in which case no lock is held), or
// Some(BlockInfo) (in which case the block is locked for reading)" (lines 347-348); "This class is thread-safe"
// (line 163). The same as Spark's BlockInfoManagerSuite "removing a block causes blocked callers to receive None",
// with the non-blocking read (a blocking one cannot be run by the sequential specification).
import org.apache.spark.storage.BlockId
import org.apache.spark.storage.BlockInfo
import org.apache.spark.storage.BlockInfoManager
import org.apache.spark.storage.TestBlockId
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBlockInfoRemovedBlockReadLockTest {
    private val bim = BlockInfoManager(false)
    private val block: BlockId = TestBlockId("block")
    private val tasks = arrayOf(Spark.taskContext(0), Spark.taskContext(1))

    init {
        bim.registerTask(0)
        bim.registerTask(1)
    }

    /** Task 0 creates the block and holds its write lock (BlockManager.doPut). */
    @Operation fun lockNewBlockForWriting(task: Int): Boolean =
        Spark.withTask(tasks[task]) { bim.lockNewBlockForWriting(block, newBlockInfo(), false) }

    /** Task 0, holding the write lock, removes the block (BlockManager.removeBlockInternal). */
    @Operation fun removeBlock(task: Int) = Spark.withTask(tasks[task]) { bim.removeBlock(block) }

    /** Task 1 tries to read the block. */
    @Operation fun lockForReading(task: Int): Boolean =
        Spark.withTask(tasks[task]) { bim.lockForReading(block, false).isDefined() }

    @Operation fun taskLockCount(task: Int): Int = bim.getTaskLockCount(task.toLong())

    @Operation fun blocks(): Int = bim.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingBlockInfoRemovedBlockReadLockTest::lockNewBlockForWriting, 0) }
                parallel {
                    thread { actor(FindingBlockInfoRemovedBlockReadLockTest::removeBlock, 0) }
                    thread { actor(FindingBlockInfoRemovedBlockReadLockTest::lockForReading, 1) }
                }
                post {
                    actor(FindingBlockInfoRemovedBlockReadLockTest::taskLockCount, 1)
                    actor(FindingBlockInfoRemovedBlockReadLockTest::blocks)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        fun newBlockInfo() = BlockInfo(
            org.apache.spark.storage.`StorageLevel$`.`MODULE$`.MEMORY_ONLY(),
            scala.reflect.`ClassTag$`.`MODULE$`.Any(),
            false,
        )

        // Loads the classes and initialises Logging, StorageLevel and the shaded Guava stripes outside the checker.
        init {
            val warm = BlockInfoManager(false)
            val ctx = Spark.taskContext(7)
            warm.registerTask(7)
            Spark.withTask(ctx) {
                check(warm.lockNewBlockForWriting(TestBlockId("warm"), newBlockInfo(), false))
                warm.downgradeLock(TestBlockId("warm"))
                warm.unlock(TestBlockId("warm"), scala.Option.apply(null))
                check(warm.lockForWriting(TestBlockId("warm"), false).isDefined())
                warm.removeBlock(TestBlockId("warm"))
                check(!warm.lockForReading(TestBlockId("warm"), false).isDefined())
            }
            check(warm.releaseAllLocksForTask(7).isEmpty())
        }
    }
}

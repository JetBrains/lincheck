// nacos-common 3.3.1 — NacosDelayTaskExecuteEngine (the server's delay/merge task engine: naming push, distro, ...).
// addTask() merges a new task with the pending one of the same key, removeTask() takes it out, both under one
// ReentrantLock over a ConcurrentHashMap (NacosDelayTaskExecuteEngine.java:85-130); processTasks() — the body of the
// engine's scheduled thread — snapshots the keys, removes each task under the lock and runs its processor outside it
// (lines 135-153). One key: processTasks() is then linearizable (it acts at the removal); with several keys it is a
// non-atomic batch that promises nothing, so the test uses one key.
// The constructor starts a scheduler thread (lines 58-62), so the engine is created once, outside the model checker,
// with a processing interval that never elapses, and emptied at the start of every execution; processTasks() is
// called by the test threads instead. The engine's ReentrantLock is therefore allocated before the run, which makes the
// classic checker hang (ToolGapOutsideLockTest): only sc and jmm are evidence for this class.
// Earlier versions were wrong tests: v1 (out/logs/v1/) returned from processTasks() the slice of a log shared by both
// threads; v2 (out/logs/v2/) let two threads run processTasks() (and so the test's processor) at the same time,
// which the engine never does.
import com.alibaba.nacos.common.task.AbstractDelayTask
import com.alibaba.nacos.common.task.NacosTask
import com.alibaba.nacos.common.task.NacosTaskProcessor
import com.alibaba.nacos.common.task.engine.NacosDelayTaskExecuteEngine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.TreeMap
import java.util.TreeSet

/** A delay task that carries a set of values; merging unites them (like the naming push task's service set). */
class MergeTask(v: Int) : AbstractDelayTask() {
    val values = TreeSet<Int>().also { it.add(v) }

    override fun merge(task: AbstractDelayTask) {
        values.addAll((task as MergeTask).values)
    }
}

/** Counts the processed tasks by their value sets (a multiset: processing order is not observable); always succeeds. */
class RecordingProcessor : NacosTaskProcessor {
    val processed = TreeMap<String, Int>()

    override fun process(task: NacosTask): Boolean {
        val k = (task as MergeTask).values.toString()
        processed[k] = (processed[k] ?: 0) + 1
        return true
    }
}

class HuntDelayEngine : NacosDelayTaskExecuteEngine("hunt-delay", 4, null, Long.MAX_VALUE / 4) {
    fun reset() = tasks.clear()
    fun processNow() = processTasks()
}

@Param(name = "v", gen = IntGen::class, conf = "1:3")
class NacosDelayTaskExecuteEngineTest {
    private val processor = RecordingProcessor()

    init {
        ENGINE.reset()
        ENGINE.setDefaultTaskProcessor(processor)
    }

    @Operation fun addTask(@Param(name = "v") v: Int) = ENGINE.addTask(KEY, MergeTask(v))
    @Operation fun removeTask(): String = (ENGINE.removeTask(KEY) as MergeTask?)?.values?.toString() ?: "none"
    /**
     * One run of the engine's scheduled processing; what it processed is reported by processed(). Only the engine's
     * single scheduler thread calls processTasks() (lines 58-62), so it and the processor's record form one group.
     */
    @Operation(nonParallelGroup = "scheduler") fun processTasks() = ENGINE.processNow()
    @Operation fun size(): Int = ENGINE.size()
    @Operation(nonParallelGroup = "scheduler") fun processed(): String = processor.processed.toString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The spec must not touch the shared engine: verification creates instances of it.
            sequentialSpecification = DelayEngineSpec::class.java
            // A task merged while a processTasks() is between taking the key snapshot and removing the task.
            addCustomScenario {
                initial { actor(NacosDelayTaskExecuteEngineTest::addTask, 1) }
                parallel {
                    thread { actor(NacosDelayTaskExecuteEngineTest::processTasks) }
                    thread { actor(NacosDelayTaskExecuteEngineTest::addTask, 2); actor(NacosDelayTaskExecuteEngineTest::removeTask) }
                }
                post { actor(NacosDelayTaskExecuteEngineTest::size); actor(NacosDelayTaskExecuteEngineTest::processed) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val KEY = "service-2"
        val ENGINE = HuntDelayEngine()

        // One full round outside the model checker loads and initialises the classes.
        init {
            val p = RecordingProcessor()
            ENGINE.setDefaultTaskProcessor(p)
            ENGINE.addTask(KEY, MergeTask(1))
            ENGINE.addTask(KEY, MergeTask(2))
            check(ENGINE.size() == 1 && ENGINE.allTaskKeys.size == 1)
            ENGINE.processNow()
            check(p.processed.toString() == "{[1, 2]=1}" && ENGINE.isEmpty)
            ENGINE.addTask(KEY, MergeTask(3))
            check((ENGINE.removeTask(KEY) as MergeTask).values.toString() == "[3]")
            ENGINE.reset()
        }
    }
}

/** Sequential model of one key of the engine: a pending set of values or nothing. */
class DelayEngineSpec {
    private var pending: TreeSet<Int>? = null

    fun addTask(v: Int) {
        val p = pending ?: TreeSet<Int>()
        p.add(v)
        pending = p
    }

    fun removeTask(): String {
        val p = pending ?: return "none"
        pending = null
        return p.toString()
    }

    private val processed = TreeMap<String, Int>()

    fun processTasks() {
        val p = pending ?: return
        pending = null
        val k = p.toString()
        processed[k] = (processed[k] ?: 0) + 1
    }

    fun size(): Int = if (pending == null) 0 else 1

    fun processed(): String = processed.toString()
}

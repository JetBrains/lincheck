// hutool 5.8.48 — cn.hutool.cron.TaskTable, the task table of the cron scheduler.
// Class Javadoc (TaskTable.java:16-19): "任务的添加、移除使用读写锁保证线程安全性"
// (adding and removing tasks are made thread-safe with a read-write lock).
// Lookups by id run while other threads add and remove tasks; ids are 2..4, a task is named after its id.
import cn.hutool.cron.TaskTable
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "id", gen = IntGen::class, conf = "2:4")
class TaskTableTest {
    private val table = TaskTable()

    @Operation fun add(@Param(name = "id") id: Int): Boolean = addTask(table, id)
    @Operation fun remove(@Param(name = "id") id: Int): Boolean = table.remove(id.toString())
    @Operation fun getTask(@Param(name = "id") id: Int): String? = (table.getTask(id.toString()) as NamedTask?)?.name

    // Three operations before the parallel part, so that the table often holds two or three tasks.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 3
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

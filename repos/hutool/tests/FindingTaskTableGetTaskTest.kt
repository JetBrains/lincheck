// hutool 5.8.48 — TaskTable.getTask(String id) returns the task of another id when a concurrent remove shifts the
// lists: the index is looked up with ids.indexOf(id) outside the lock (TaskTable.java:199-205), and only the
// element read getTask(index) takes the read lock (lines 182-190).
import cn.hutool.cron.TaskTable
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTaskTableGetTaskTest {
    private val table = TaskTable()

    @Operation fun add(id: Int): Boolean = addTask(table, id)
    @Operation fun remove(id: Int): Boolean = table.remove(id.toString())
    @Operation fun getTask(id: Int): String? = (table.getTask(id.toString()) as NamedTask?)?.name

    // Tasks 2, 3, 4; one thread looks up task 3 while the other removes task 2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingTaskTableGetTaskTest::add, 2)
                    actor(FindingTaskTableGetTaskTest::add, 3)
                    actor(FindingTaskTableGetTaskTest::add, 4)
                }
                parallel {
                    thread { actor(FindingTaskTableGetTaskTest::getTask, 3) }
                    thread { actor(FindingTaskTableGetTaskTest::remove, 2) }
                }
                post { actor(FindingTaskTableGetTaskTest::getTask, 4) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

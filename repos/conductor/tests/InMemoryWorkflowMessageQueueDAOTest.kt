// Conductor 3.33.3 — com.netflix.conductor.core.dao.InMemoryWorkflowMessageQueueDAO: the default workflow message
// queue DAO when no Redis-backed one is configured. "backed by a HashMap of bounded LinkedList queues, with all access
// serialized via synchronized" (class Javadoc). push rejects a full queue with IllegalStateException
// (maxQueueSize = 2 here), pop takes up to maxCount messages from the head, size and delete per workflow id.
import com.netflix.conductor.common.model.WorkflowMessage
import com.netflix.conductor.core.config.WorkflowMessageQueueProperties
import com.netflix.conductor.core.dao.InMemoryWorkflowMessageQueueDAO
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "wf", gen = IntGen::class, conf = "2:3")
@Param(name = "msg", gen = IntGen::class, conf = "2:4")
@Param(name = "n", gen = IntGen::class, conf = "1:2")
class InMemoryWorkflowMessageQueueDAOTest {
    private val dao = InMemoryWorkflowMessageQueueDAO(WorkflowMessageQueueProperties().also { it.maxQueueSize = 2 })

    @Operation fun push(@Param(name = "wf") wf: Int, @Param(name = "msg") msg: Int): Boolean =
        try {
            dao.push("w$wf", WorkflowMessage("m$msg", "w$wf", null, null))
            true
        } catch (e: IllegalStateException) {
            false
        }

    @Operation fun pop(@Param(name = "wf") wf: Int, @Param(name = "n") n: Int): String {
        val sb = StringBuilder("[")
        for (m in dao.pop("w$wf", n)) sb.append(m.id).append(';')
        return sb.append(']').toString()
    }

    @Operation fun size(@Param(name = "wf") wf: Int): Long = dao.size("w$wf")

    @Operation fun delete(@Param(name = "wf") wf: Int) = dao.delete("w$wf")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Apache Cassandra 5.0.9 — org.apache.cassandra.utils.concurrent.OpOrder:
// operations (start/close of Groups) against barriers (issue / isAfter / "all prior operations finished").
// Built from volatile fields, CAS and one synchronized block: a lock-free structure worth one test (GUIDE 3a.4).
import org.apache.cassandra.utils.concurrent.OpOrder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Every scenario thread owns one slot and has at most one operation open in it
 * ("Once the operation is completed Ordered.close() MUST be called EXACTLY once for this operation").
 * Two barriers exist; each is issued at most once ("may only happen once per Barrier"), by the single flusher.
 */
@Param(name = "thread", gen = ThreadIdGen::class)
class OpOrderTest {
    private val order = OpOrder()
    private val barriers = arrayOf(order.newBarrier(), order.newBarrier())
    private var issued = 0                                  // touched by the "flusher" group only
    private val open = arrayOfNulls<OpOrder.Group>(SLOTS)   // slot i is touched by one thread at a time

    // Thread ids (ThreadIdGen): 0 = init part, 1..2 = parallel threads, 3 = post part; modulo SLOTS the init and
    // the post part share a slot with a parallel thread, which they precede/follow.
    private fun slot(thread: Int) = thread % SLOTS

    @Operation fun start(@Param(name = "thread") thread: Int): Boolean {
        val s = slot(thread)
        if (open[s] != null) return false
        open[s] = order.start()
        return true
    }

    @Operation fun close(@Param(name = "thread") thread: Int): Boolean {
        val s = slot(thread)
        val group = open[s] ?: return false
        open[s] = null
        group.close()
        return true
    }

    /** For the operation open in this slot: "true if group was started prior to the issuing of the barrier", per barrier. */
    @Operation fun startedBeforeBarriers(@Param(name = "thread") thread: Int): String {
        val group = open[slot(thread)] ?: return "none"
        return "${barriers[0].isAfter(group)},${barriers[1].isAfter(group)}"
    }

    @Operation(nonParallelGroup = "flusher") fun issue(): Int {
        if (issued == barriers.size) return -1
        barriers[issued].issue()
        return issued++
    }

    /** For every issued barrier: have all operations started before its issue completed (the non-blocking form of await()). */
    @Operation(nonParallelGroup = "flusher") fun priorOperationsFinished(): String =
        (0 until issued).joinToString(",") { barriers[it].syncPoint.isFinished.toString() }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    private companion object { const val SLOTS = 2 }
}

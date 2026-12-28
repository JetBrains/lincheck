// Conversant Disruptor 1.2.21 — DisruptorBlockingQueue.remove(Object), which locks the whole ring by advancing
// both cursors with CAS and restores them with volatile stores, against offer and poll.
import com.conversantmedia.util.concurrent.DisruptorBlockingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * remove(Object): "This interface has been fixed to be properly concurrent, but will block the entire queue".
 * Two values only, so that remove finds what offer added. Capacity 2.
 */
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class DisruptorRemoveTest {
    private val q = DisruptorBlockingQueue<Int>(2)

    @Operation fun offer(@Param(name = "v") x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun remove(@Param(name = "v") x: Int): Boolean = q.remove(x)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}

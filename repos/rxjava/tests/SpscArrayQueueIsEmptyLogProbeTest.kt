// Diagnostic probe: SpscArrayQueueIsEmptyTest with scenario logging, to compare which random scenarios
// the classic and the experimental checker run (classic fails, sc/jmm pass on the random scenarios).
import io.reactivex.rxjava3.operators.SpscArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SpscArrayQueueIsEmptyLogProbeTest {
    private val q = SpscArrayQueue<Int>(8)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

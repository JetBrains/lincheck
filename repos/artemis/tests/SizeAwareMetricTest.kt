// Apache Artemis 2.57.0 — SizeAwareMetric, the size counter behind address paging and blocking
// (PagingStoreImpl, PagingManagerImpl): addSize() updates the volatile `size` with addAndGet and then moves the
// volatile `flag` between FREE and OVER_SIZE with CAS, deciding from the value its own addAndGet returned.
// Configured as the broker configures it: lower mark = max size (here 2), message-count limit disabled.
// All shared accesses are volatile or CAS, so `sc` and `jmm` cannot differ; this is an interleaving test.
import org.apache.activemq.artemis.utils.SizeAwareMetric
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SizeAwareMetricTest {
    private val metric = SizeAwareMetric(2, 2, -1, -1)

    @Operation fun add(): Long = metric.addSize(1)
    @Operation fun remove(): Long = metric.addSize(-1)
    @Operation fun isOver(): Boolean = metric.isOver()
    @Operation fun getSize(): Long = metric.getSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the class and its SLF4J logger once, outside the model checker.
        init {
            val warm = SizeAwareMetric(2, 2, -1, -1)
            warm.addSize(1); warm.addSize(1)
            check(warm.isOver())
            warm.addSize(-1)
            check(!warm.isOver())
        }
    }
}

// Apache Artemis 2.57.0 — SizeAwareMetric stays "over" with size 0 after a concurrent increase and decrease.
// Same configuration as the upstream SizeAwareMetricTest.testMTOverAndUnder: max size 1, lower mark 1,
// message-count limit disabled. One thread adds 1 while another removes 1; afterwards the size is 0.
// In both sequential orders isOver() is then false.
import org.apache.activemq.artemis.utils.SizeAwareMetric
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSizeAwareMetricStuckOverTest {
    private val metric = SizeAwareMetric(1, 1, -1, -1)

    @Operation fun add(): Long = metric.addSize(1)
    @Operation fun remove(): Long = metric.addSize(-1)
    @Operation fun isOver(): Boolean = metric.isOver()
    @Operation fun getSize(): Long = metric.getSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSizeAwareMetricStuckOverTest::add) }
                    thread { actor(FindingSizeAwareMetricStuckOverTest::remove) }
                }
                post { actor(FindingSizeAwareMetricStuckOverTest::isOver); actor(FindingSizeAwareMetricStuckOverTest::getSize) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the class and its SLF4J logger once, outside the model checker.
        init {
            val warm = SizeAwareMetric(1, 1, -1, -1)
            warm.addSize(1)
            check(warm.isOver())
            warm.addSize(-1)
            check(!warm.isOver())
        }
    }
}

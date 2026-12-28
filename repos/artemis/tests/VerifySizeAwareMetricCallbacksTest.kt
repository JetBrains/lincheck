// Verifier's test for F2. SizeAwareMetric wired the way PagingStoreImpl wires it (lower mark = limit,
// over -> full = true, under -> full = false; PagingStoreImpl.java:220-221, 263-270 on apache/artemis main),
// with counters for the callbacks. One thread adds 1 while another removes 1; afterwards the state is read.
// Sequentially: add first -> [0, false, false, 1, 1]; remove first -> [0, false, false, 0, 0].
import java.util.concurrent.atomic.AtomicInteger
import org.apache.activemq.artemis.utils.SizeAwareMetric
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifySizeAwareMetricCallbacksTest {
    private val overCalls = AtomicInteger()
    private val underCalls = AtomicInteger()
    @Volatile private var full = false
    private val metric = SizeAwareMetric(1, 1, -1, -1)
        .setOverCallback { full = true; overCalls.incrementAndGet() }
        .setUnderCallback { full = false; underCalls.incrementAndGet() }

    @Operation fun add(): Long = metric.addSize(1)
    @Operation fun remove(): Long = metric.addSize(-1)

    // [size, isOver, full, over() calls, under() calls]
    @Operation fun state(): List<Any> =
        listOf(metric.getSize(), metric.isOver(), full, overCalls.get(), underCalls.get())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifySizeAwareMetricCallbacksTest::add) }
                    thread { actor(VerifySizeAwareMetricCallbacksTest::remove) }
                }
                post { actor(VerifySizeAwareMetricCallbacksTest::state) }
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

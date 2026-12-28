// resilience4j-core 2.4.0 — EventProcessor.hasConsumers() reads the plain field consumerRegistered without the
// lock under which onEvent()/registerConsumer() write it: a publishing thread can see the registration and
// then stop seeing it, so an event is dropped although an earlier event was already delivered.
import io.github.resilience4j.core.EventConsumer
import io.github.resilience4j.core.EventProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class FindingEventProcessorFlagTest {
    private val processor = EventProcessor<TestEvent>()
    private val delivered = AtomicInteger()

    @Operation fun onEvent() = processor.onEvent(object : EventConsumer<TestEvent> {
        override fun consumeEvent(event: TestEvent) { delivered.incrementAndGet() }
    })

    /** The publishing idiom of all resilience4j components; returns the number of consumers reached. */
    @Operation(nonParallelGroup = "publisher")
    fun publish(): Int {
        val before = delivered.get()
        if (processor.hasConsumers()) processor.processEvent(TestEvent())
        return delivered.get() - before
    }

    // One thread registers the only consumer while another publishes two events:
    // once the first event has reached the consumer, the second one must reach it too.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingEventProcessorFlagTest::onEvent) }
                    thread {
                        actor(FindingEventProcessorFlagTest::publish)
                        actor(FindingEventProcessorFlagTest::publish)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

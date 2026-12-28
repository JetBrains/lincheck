// resilience4j-core 2.4.0 — EventProcessor, the event publisher behind CircuitBreaker, RateLimiter and Bulkhead:
// consumers live in a CopyOnWriteArraySet and a ConcurrentHashMap, but "is any consumer registered" is a plain
// boolean (consumerRegistered) written under a ReentrantLock and read by hasConsumers() without it.
import io.github.resilience4j.core.EventConsumer
import io.github.resilience4j.core.EventProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TestEvent

class EventProcessorTest {
    private val processor = EventProcessor<TestEvent>()
    private val delivered = AtomicInteger()

    private fun newConsumer() = object : EventConsumer<TestEvent> {
        override fun consumeEvent(event: TestEvent) { delivered.incrementAndGet() }
    }

    /** Registers one more consumer of all events. */
    @Operation fun onEvent() = processor.onEvent(newConsumer())

    /** Registers one more consumer of TestEvent only. */
    @Operation fun registerConsumer() = processor.registerConsumer(TestEvent::class.java.name, newConsumer())

    @Operation fun hasConsumers(): Boolean = processor.hasConsumers()

    /**
     * Publishes one event the way every resilience4j component does
     * (`if (eventProcessor.hasConsumers()) eventProcessor.consumeEvent(event)`, e.g. SemaphoreBulkhead.java:249)
     * and returns the number of consumers it was delivered to; consumers run in the publishing thread.
     * Publishing is kept in one thread so that the delivery count is exact.
     */
    @Operation(nonParallelGroup = "publisher")
    fun publish(): Int {
        val before = delivered.get()
        if (processor.hasConsumers()) processor.processEvent(TestEvent())
        return delivered.get() - before
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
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
}

// resilience4j-bulkhead / resilience4j-core 2.4.0 — EventProcessor.consumerRegistered is a plain boolean
// written under a lock by onEvent()/registerConsumer() and read without it by hasConsumers():
// a thread that publishes events may see the registration and then stop seeing it.
import io.github.resilience4j.bulkhead.BulkheadConfig
import io.github.resilience4j.bulkhead.event.BulkheadEvent
import io.github.resilience4j.bulkhead.internal.SemaphoreBulkhead
import io.github.resilience4j.core.EventConsumer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

class FindingBulkheadEventFlagTest {
    private val bulkhead = SemaphoreBulkhead(
        "test",
        BulkheadConfig.custom().maxConcurrentCalls(2).maxWaitDuration(Duration.ZERO).build(),
    )
    private val delivered = AtomicInteger()

    @Operation fun register() {
        bulkhead.eventPublisher.onEvent(object : EventConsumer<BulkheadEvent> {
            override fun consumeEvent(event: BulkheadEvent) { delivered.incrementAndGet() }
        })
    }

    /** Enters the bulkhead and reports to how many consumers the event of this call was delivered. */
    @Operation(nonParallelGroup = "publisher")
    fun tryAcquire(): String {
        val before = delivered.get()
        val permitted = bulkhead.tryAcquirePermission()
        return "permitted=$permitted delivered=${delivered.get() - before}"
    }

    // One thread registers the only consumer while another enters the bulkhead twice:
    // once the first call has delivered its event, the second call must deliver its event too.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBulkheadEventFlagTest::register) }
                    thread {
                        actor(FindingBulkheadEventFlagTest::tryAcquire)
                        actor(FindingBulkheadEventFlagTest::tryAcquire)
                    }
                }
            }
        }
    }

    // Every bulkhead event stamps itself with ZonedDateTime.now(): initialize the java.time classes
    // before the checker starts (a JDK class initializer inside the checked code is a tool gap).
    private fun warmUp() { java.time.ZonedDateTime.now() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }

    /** Without the warm-up: java.time.ZoneId.<clinit> runs inside the checked code and the checker throws. */
    @Test fun scWithoutWarmUp() = options().model(Model.SC).checkOrFail(this::class.java)
}

// Spring Boot 4.2.0 — MaximumAllowableTagsMeterFilter shared by two registries, as MeterRegistryPostProcessor.applyFilters
// installs every MeterFilter bean in every MeterRegistry. Each registry calls MeterFilter.accept under its own
// meterMapLock (Micrometer 1.18.0 MeterRegistry.java:711-715), which does not serialize the two registries: two counters
// with two new "uri" values registered in the two registries at the same time are both real (not no-op) counters
// although the cap allows one value.
import io.micrometer.core.instrument.noop.NoopCounter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.apache.commons.logging.LogFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.boot.micrometer.metrics.MaximumAllowableTagsMeterFilter

class FindingMaxTagsTwoRegistriesTest {
    private val filter = MaximumAllowableTagsMeterFilter("http.client.requests", "uri", 1)
    private val r1 = SimpleMeterRegistry()
    private val r2 = SimpleMeterRegistry()

    init {
        r1.config().meterFilter(filter)
        r2.config().meterFilter(filter)
    }

    /** Registers a counter with uri=/u2 in the first registry; true iff it is a real counter (the filter accepted it). */
    @Operation fun register1(): Boolean = r1.counter("http.client.requests", "uri", "/u2") !is NoopCounter

    /** Registers a counter with uri=/u3 in the second registry; true iff it is a real counter. */
    @Operation fun register2(): Boolean = r2.counter("http.client.requests", "uri", "/u3") !is NoopCounter

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingMaxTagsTwoRegistriesTest::register1) }
                    thread { actor(FindingMaxTagsTwoRegistriesTest::register2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        private val julLogger = java.util.logging.Logger.getLogger(MaximumAllowableTagsMeterFilter::class.java.name)

        // Initialise the logging backends and Micrometer's static state once, before any run.
        init {
            julLogger.level = java.util.logging.Level.OFF
            LogFactory.getLog(MaximumAllowableTagsMeterFilter::class.java)
            val warmUp = SimpleMeterRegistry()
            warmUp.config().meterFilter(MaximumAllowableTagsMeterFilter("x", "uri", 1))
            warmUp.counter("x", "uri", "/a")
            warmUp.counter("x", "uri", "/b")
        }
    }
}

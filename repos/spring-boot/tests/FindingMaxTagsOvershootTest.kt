// Spring Boot 4.2.0 — MaximumAllowableTagsMeterFilter (spring-boot-micrometer-metrics): the cardinality cap on a tag.
// accept() checks `observedTagValues.size() >= maximumTagValues` and adds the new value afterwards (check-then-act on a
// ConcurrentHashMap key set), so two meters with two new tag values that arrive at the same time are both accepted
// although the cap allows one. Spring Boot installs the same filter bean in every MeterRegistry it post-processes
// (MeterRegistryPostProcessor.applyFilters), and each registry serializes accept() only under its own lock.
import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.Tags
import org.apache.commons.logging.LogFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.boot.micrometer.metrics.MaximumAllowableTagsMeterFilter

class FindingMaxTagsOvershootTest {
    // At most one value of the "uri" tag on meters named "http.client.requests*".
    private val filter = MaximumAllowableTagsMeterFilter("http.client.requests", "uri", 1)

    /** The reply of the filter for a counter "http.client.requests" with tag uri=/u<u>: NEUTRAL or DENY. */
    @Operation fun accept(u: Int): String {
        val uri = if (u == 2) "/u2" else "/u3"
        val id = Meter.Id("http.client.requests", Tags.of("uri", uri), null, null, Meter.Type.COUNTER)
        return filter.accept(id).name
    }

    // Two meters with two different new tag values are registered at the same time: only one may pass.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingMaxTagsOvershootTest::accept, 2) }
                    thread { actor(FindingMaxTagsOvershootTest::accept, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // The filter's constructor calls LogFactory.getLog; discover the logging backend once, before any run,
        // and silence the java.util.logging fallback so the "maximum reached" warning never writes inside a run.
        private val julLogger = java.util.logging.Logger.getLogger(MaximumAllowableTagsMeterFilter::class.java.name)

        init {
            julLogger.level = java.util.logging.Level.OFF
            LogFactory.getLog(MaximumAllowableTagsMeterFilter::class.java)
        }
    }
}

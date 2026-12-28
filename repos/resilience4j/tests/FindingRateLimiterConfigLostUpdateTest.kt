// resilience4j-ratelimiter 2.4.0 — AtomicRateLimiter: changeLimitForPeriod() and changeTimeoutDuration()
// build the new config from a state read *outside* their CAS loop, so two concurrent changes of
// different settings can overwrite each other (lost update).
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.function.Supplier

class FindingRateLimiterConfigLostUpdateTest {
    private val limiter = AtomicRateLimiter(
        "test",
        RateLimiterConfig.custom()
            .limitForPeriod(2)
            .limitRefreshPeriod(Duration.ofNanos(1000))
            .timeoutDuration(Duration.ZERO)
            .build(),
        Supplier<Long> { 0L },
    )

    @Operation fun changeLimitForPeriod(limit: Int) = limiter.changeLimitForPeriod(limit)
    @Operation fun changeTimeoutNanos(nanos: Int) = limiter.changeTimeoutDuration(Duration.ofNanos(nanos.toLong()))
    @Operation fun config(): String =
        limiter.rateLimiterConfig.let { "limitForPeriod=${it.limitForPeriod} timeoutNanos=${it.timeoutDuration.toNanos()}" }

    // One thread changes the limit, another the timeout; afterwards both changes must be in effect.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRateLimiterConfigLostUpdateTest::changeLimitForPeriod, 5) }
                    thread { actor(FindingRateLimiterConfigLostUpdateTest::changeTimeoutNanos, 7) }
                }
                post { actor(FindingRateLimiterConfigLostUpdateTest::config) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

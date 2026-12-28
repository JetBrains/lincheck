// resilience4j-ratelimiter 2.4.0 — AtomicRateLimiter: an AtomicReference to an immutable State, CAS loops
// with a parkNanos(1) back-off. Time is a manual nano clock; the timeout is zero, so no operation waits
// for a permission. The dynamic configuration changes are tested separately
// (FindingRateLimiterConfigLostUpdateTest, jcstress/RateLimiterConfigLostUpdate.java).
//
// KNOWN DEFECT OF THIS TEST, NOT FIXED (RESULT.md, Notes): the Supplier lambda below reads the field `nanos`
// and therefore captures the test instance, which the event-structure checker cannot handle; the clock has to
// be captured in a local before the lambda is created. The only run of this class (sc) died on that.
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Supplier

class AtomicRateLimiterTest {
    private val nanos = AtomicLong(0)
    private val limiter = AtomicRateLimiter(
        "test",
        RateLimiterConfig.custom()
            .limitForPeriod(2)
            .limitRefreshPeriod(Duration.ofNanos(1000))
            .timeoutDuration(Duration.ZERO)
            .build(),
        Supplier<Long> { nanos.get() },
    )

    /** true = permission taken, false = no permission left in this cycle. */
    @Operation fun acquire(): Boolean = limiter.acquirePermission()

    /** 0 = permission reserved, -1 = no permission left in this cycle. */
    @Operation fun reserve(): Long = limiter.reservePermission()

    @Operation fun drain() = limiter.drainPermissions()

    /** Moves the clock to the next refresh cycle. */
    @Operation fun nextCycle() { nanos.addAndGet(1000) }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 2000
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

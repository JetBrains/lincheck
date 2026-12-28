// resilience4j-circuitbreaker 2.4.0 — CircuitBreakerStateMachine: AtomicReference to the current state,
// AtomicBoolean guards for the one-shot transitions, and the sliding-window metrics underneath.
// Covers the CLOSED accounting and the CLOSED -> OPEN transition with a fixed clock (OPEN never expires)
// and without the scheduler; see RESULT.md for the operations that are left out and why.
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowSynchronizationStrategy
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType
import io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

class CircuitBreakerStateMachineTest {
    // Opens when at least 2 of the last 3 recorded calls failed (3 calls are needed before the rate is computed).
    private val circuitBreaker = CircuitBreakerStateMachine(
        "test",
        CircuitBreakerConfig.custom()
            .slidingWindow(3, 3, SlidingWindowType.COUNT_BASED, SlidingWindowSynchronizationStrategy.LOCK_FREE)
            .failureRateThreshold(60f)
            .waitDurationInOpenState(Duration.ofSeconds(60))
            .clock(Clock.fixed(Instant.ofEpochSecond(1_000), ZoneOffset.UTC))
            .build(),
    )
    private val error = RuntimeException("recorded failure")

    @Operation fun tryAcquirePermission(): Boolean = circuitBreaker.tryAcquirePermission()
    @Operation fun onSuccess() = circuitBreaker.onSuccess(1, TimeUnit.MILLISECONDS)
    @Operation fun onError() = circuitBreaker.onError(1, TimeUnit.MILLISECONDS, error)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 20
            invocationsPerScenario = 2000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

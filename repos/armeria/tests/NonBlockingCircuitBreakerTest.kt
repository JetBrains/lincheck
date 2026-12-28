// Armeria 1.43.1 — NonBlockingCircuitBreaker over SlidingWindowCounter: the state is an AtomicReference of immutable
// State objects, the counter rotates buckets with a CAS and sums them from a ConcurrentLinkedQueue of LongAdders.
// A manual ticker (CircuitBreakerBuilder.ticker, package-private) replaces System.nanoTime(); `tick` advances it.
// Configuration: one request is enough, more than 50% failures opens the circuit, every window is 10 ns.
// Result: the two custom scenarios pass; a random one fails under all three checkers because a failure that loses
// the bucket-rotation CAS is counted in the winner's sum one update early (approximate statistics, BY-DESIGN).
package com.linecorp.armeria.client.circuitbreaker

import com.linecorp.armeria.common.util.Ticker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/** A ticker that only moves when the test says so. */
class ManualTicker : Ticker {
    private val now = AtomicLong(1_000L)
    override fun read(): Long = now.get()
    fun advance() {
        now.addAndGet(10L)
    }
}

class NonBlockingCircuitBreakerTest {
    private val ticker = ManualTicker()
    private val cb: CircuitBreaker = CircuitBreaker.builder("cb")
        .ticker(ticker)
        .failureRateThreshold(0.5)
        .minimumRequestThreshold(1)
        .counterUpdateInterval(Duration.ofNanos(10))
        .counterSlidingWindow(Duration.ofNanos(100))
        .circuitOpenWindow(Duration.ofNanos(10))
        .trialRequestInterval(Duration.ofNanos(10))
        .build()

    @Operation fun success() = cb.onSuccess()
    @Operation fun failure() = cb.onFailure()
    @Operation fun tryRequest(): Boolean = cb.tryRequest()
    @Operation fun state(): String = cb.circuitState().name
    @Operation fun tick() = ticker.advance()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1_000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 3
            operationsAfter = 1
            // OPEN whose window has passed: CircuitState.HALF_OPEN promises "only one trial request at a time".
            addCustomScenario {
                initial {
                    actor(NonBlockingCircuitBreakerTest::failure)
                    actor(NonBlockingCircuitBreakerTest::tick)
                    actor(NonBlockingCircuitBreakerTest::failure)
                    actor(NonBlockingCircuitBreakerTest::tick)
                }
                parallel {
                    thread { actor(NonBlockingCircuitBreakerTest::tryRequest) }
                    thread { actor(NonBlockingCircuitBreakerTest::tryRequest) }
                }
                post { actor(NonBlockingCircuitBreakerTest::state) }
            }
            // Two failures that both find the current bucket expired and race to rotate it.
            addCustomScenario {
                initial {
                    actor(NonBlockingCircuitBreakerTest::success)
                    actor(NonBlockingCircuitBreakerTest::tick)
                }
                parallel {
                    thread { actor(NonBlockingCircuitBreakerTest::failure); actor(NonBlockingCircuitBreakerTest::state) }
                    thread { actor(NonBlockingCircuitBreakerTest::failure); actor(NonBlockingCircuitBreakerTest::tryRequest) }
                }
                post { actor(NonBlockingCircuitBreakerTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

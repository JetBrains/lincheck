// Runs every code path the failsafe tests use once, before Lincheck starts, so that no class initialiser
// (the enum switch map of CircuitBreakerImpl, Durations, the state classes, BitSet, CompletableFuture)
// runs for the first time inside an explored execution.
import dev.failsafe.Bulkhead
import dev.failsafe.CircuitBreaker
import dev.failsafe.RateLimiter
import java.time.Duration

object FailsafeWarmUp {
    init {
        try {
            val cb = CircuitBreaker.builder<Any?>().withFailureThreshold(2).withDelay(Duration.ZERO).build()
            cb.tryAcquirePermit(); cb.recordSuccess(); cb.recordFailure(); cb.recordFailure()
            cb.tryAcquirePermit(); cb.recordFailure(); cb.recordFailure(); cb.tryAcquirePermit(); cb.recordSuccess()
            cb.open(); cb.halfOpen(); cb.close(); cb.state; cb.failureCount; cb.successCount

            val timed = CircuitBreaker.builder<Any?>().withFailureThreshold(3, Duration.ofHours(1)).build()
            timed.recordSuccess(); timed.recordFailure(); timed.failureCount; timed.successCount
            timed.tryAcquirePermit(); timed.recordFailure(); timed.recordFailure(); timed.tryAcquirePermit(); timed.state

            val bulkhead = Bulkhead.of<Any?>(1)
            bulkhead.tryAcquirePermit(); bulkhead.tryAcquirePermit(Duration.ZERO)
            bulkhead.releasePermit(); bulkhead.releasePermit()

            val bursty = RateLimiter.burstyBuilder<Any?>(2, Duration.ofHours(1)).build()
            bursty.tryAcquirePermits(2); bursty.tryAcquirePermit()
            val smooth = RateLimiter.smoothBuilder<Any?>(Duration.ofHours(1)).build()
            smooth.tryAcquirePermit(); smooth.tryAcquirePermits(2)
        } catch (e: Throwable) {
            println("HUNT_NOTE warm-up failed: $e")
        }
    }

    fun ensure() {}
}

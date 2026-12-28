// concurrency-limits 0.5.4 — BlockingLimiter over a SimpleLimiter of limit 1: the control for
// FindingLifoLostWakeupTest, the same scenario on the other blocking decorator.
// BlockingLimiter calls the delegate and waits inside one synchronized block, and the release notifies
// under the same monitor, so no wakeup can fall between the failed attempt and the wait.
import com.netflix.concurrency.limits.Limiter
import com.netflix.concurrency.limits.limit.SettableLimit
import com.netflix.concurrency.limits.limiter.BlockingLimiter
import com.netflix.concurrency.limits.limiter.SimpleLimiter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

class BlockingLimiterWakeupTest {
    private val delegate = SimpleLimiter.newBuilder()
        .limit(SettableLimit.startingAt(1))
        .nanoClock(ConstClock())
        .metricRegistry(NoopRegistry())
        .build<String>()

    // The timeout must stay below BlockingLimiter.MAX_TIMEOUT (one hour).
    private val limiter = BlockingLimiter.wrap(delegate, Duration.ofMinutes(59))

    @Volatile private var first: Limiter.Listener? = null

    @Operation fun acquireFirst(): Boolean {
        val l = limiter.acquire("c")
        first = l.orElse(null)
        return l.isPresent
    }

    @Operation fun releaseFirst(): Boolean {
        val l = first ?: return false
        l.onSuccess()
        return true
    }

    @Operation fun acquireSecond(): Boolean = limiter.acquire("c").isPresent

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            sequentialSpecification = BlockingAcquireSpec::class.java
            addCustomScenario {
                initial { actor(BlockingLimiterWakeupTest::acquireFirst) }
                parallel {
                    thread { actor(BlockingLimiterWakeupTest::acquireSecond) }
                    thread { actor(BlockingLimiterWakeupTest::releaseFirst) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

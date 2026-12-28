// concurrency-limits 0.5.4 — LifoBlockingLimiter over a SimpleLimiter of limit 1.
// One request holds the only token; a second request blocks while the first one is released.
// The second request has to get the token: a blocked request is woken when a token is released.
// Suspicion: tryAcquire() fails on the delegate, the release runs unblock() on a still empty backlog,
// and only then does the request enqueue itself and wait — a lost wakeup.
import com.netflix.concurrency.limits.Limiter
import com.netflix.concurrency.limits.limit.SettableLimit
import com.netflix.concurrency.limits.limiter.LifoBlockingLimiter
import com.netflix.concurrency.limits.limiter.SimpleLimiter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLifoLostWakeupTest {
    private val delegate = SimpleLimiter.newBuilder()
        .limit(SettableLimit.startingAt(1))
        .nanoClock(ConstClock())
        .metricRegistry(NoopRegistry())
        .build<String>()

    // A backlog timeout of an hour: the blocked request must be woken by the release, not by the timeout.
    private val limiter = LifoBlockingLimiter.newBuilder(delegate)
        .backlogTimeoutMillis(3_600_000L)
        .build()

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
                initial { actor(FindingLifoLostWakeupTest::acquireFirst) }
                parallel {
                    thread { actor(FindingLifoLostWakeupTest::acquireSecond) }
                    thread { actor(FindingLifoLostWakeupTest::releaseFirst) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

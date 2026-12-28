// concurrency-limits 0.5.4 — helpers shared by the tests.
// Everything here is created in the test class constructor, which Lincheck runs outside the analysed code,
// so no singleton or JDK-cached lambda of the library's defaults is touched inside an execution.
import com.netflix.concurrency.limits.Limit
import com.netflix.concurrency.limits.MetricRegistry
import com.netflix.concurrency.limits.limiter.AbstractPartitionedLimiter
import java.util.function.Consumer
import java.util.function.LongSupplier
import java.util.function.Supplier

/** A metric registry whose listeners and counters are fresh objects that do nothing. */
class NoopRegistry : MetricRegistry {
    override fun distribution(id: String, vararg tagNameValuePairs: String): MetricRegistry.SampleListener =
        object : MetricRegistry.SampleListener {
            override fun addSample(value: Number) {}
        }

    override fun gauge(id: String, supplier: Supplier<Number>, vararg tagNameValuePairs: String) {}

    override fun counter(id: String, vararg tagNameValuePairs: String): MetricRegistry.Counter =
        object : MetricRegistry.Counter {
            override fun increment() {}
        }
}

/** A nanosecond clock that never moves: no wall-clock time inside the tests. */
class ConstClock : LongSupplier {
    override fun getAsLong(): Long = 0L
}

/** A delegate limit for `WindowedLimit` that records the RTT of the last sample window it was given. */
class RecordingLimit : Limit {
    @Volatile var lastRtt: Long = -1L
    override fun getLimit(): Int = 10
    override fun notifyOnChange(consumer: Consumer<Int>) {}
    override fun onSample(startTime: Long, rtt: Long, inflight: Int, didDrop: Boolean) {
        lastRtt = rtt
    }
}

/** `AbstractPartitionedLimiter.Builder` is abstract; this is the trivial concrete builder. */
class PartitionedBuilder : AbstractPartitionedLimiter.Builder<PartitionedBuilder, String>() {
    override fun self(): PartitionedBuilder = this
}

/** Resolves the partition name from the context, which is the name itself. */
class IdentityResolver : java.util.function.Function<String, String> {
    override fun apply(t: String): String = t
}

/**
 * Sequential specification of the blocking-acquire scenario: the limit is 1, `acquireFirst` takes the only token,
 * `releaseFirst` returns it, and `acquireSecond` blocks (timeout: about an hour) until a token is free.
 * Since `releaseFirst` is in the scenario, every correct execution ends with `acquireSecond` = true.
 * An explicit specification is needed because running the real limiter sequentially with `acquireSecond`
 * before `releaseFirst` would block the verifier for an hour.
 */
class BlockingAcquireSpec {
    private var held = false
    fun acquireFirst(): Boolean { held = true; return true }
    fun releaseFirst(): Boolean { val was = held; held = false; return was }
    fun acquireSecond(): Boolean = true
}

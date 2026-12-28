// Helpers shared by the tests of software.amazon.awssdk:utils 2.60.1.
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import software.amazon.awssdk.utils.async.AddingTrailingDataSubscriber
import software.amazon.awssdk.utils.async.SimplePublisher
import software.amazon.awssdk.utils.cache.CachedSupplier
import software.amazon.awssdk.utils.cache.RefreshResult
import software.amazon.awssdk.utils.cache.lru.LruCache
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong

/**
 * A subscriber that records the signals it receives, e.g. `subscribe,2,complete`.
 * It is thread-safe on its own (a monitor and a volatile field), so every race a checker reports is in the library.
 *
 * @param initialRequest demand requested from `onSubscribe`; 0 leaves requesting to [request].
 * @param subscribeLoggedOnReturn log `subscribe` when `onSubscribe` returns (after the initial request) instead of
 *   when it is entered: then a signal delivered before `onSubscribe` has returned shows up in front of `subscribe`.
 */
class Recorder(
    private val initialRequest: Long,
    private val subscribeLoggedOnReturn: Boolean = false,
) : Subscriber<Int> {
    @Volatile private var subscription: Subscription? = null
    private var events = ""

    override fun onSubscribe(s: Subscription) {
        if (!subscribeLoggedOnReturn) record("subscribe")
        subscription = s
        if (initialRequest > 0) s.request(initialRequest)
        if (subscribeLoggedOnReturn) record("subscribe")
    }

    override fun onNext(t: Int) = record("$t")
    override fun onError(t: Throwable) = record("error")
    override fun onComplete() = record("complete")

    fun request(n: Long) {
        subscription?.request(n)
    }

    fun cancel() {
        subscription?.cancel()
    }

    private fun record(e: String) {
        synchronized(this) { events = if (events.isEmpty()) e else "$events,$e" }
    }

    /** Everything received so far. */
    fun log(): String = synchronized(this) { events }
}

/** An upstream subscription that adds up the demand it is asked for. */
class UpstreamSubscription : Subscription {
    val requested = AtomicLong()
    @Volatile var cancelled = false
    override fun request(n: Long) {
        requested.addAndGet(n)
    }
    override fun cancel() {
        cancelled = true
    }
}

/**
 * A clock the test moves by hand in steps of 10 s; [step] is the only state.
 * The instants are created once, outside the checker: an Instant allocated inside java.time during an explored
 * execution got a new identity on replay, and the experimental checker failed (first version of CachedSupplierTest).
 */
class ManualClock : Clock() {
    @Volatile var step = 0
    override fun instant(): Instant = TIMES[step]
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this

    companion object {
        /** 1000 s, 1010 s, … after the epoch. */
        val TIMES: Array<Instant> = Array(8) { Instant.ofEpochSecond(1000L + 10L * it) }
    }
}

/**
 * Runs the code paths of the tests once, sequentially, before any model checker is attached:
 * class loading and the static initialisers (the SDK's loggers on top of slf4j's no-op logger, enum switch maps,
 * java.time constants) stay out of the explored executions.
 */
object AwsWarmUp {
    init {
        run {
            val p = SimplePublisher<Int>()
            val r = Recorder(1, true)
            p.send(1)
            p.subscribe(r)
            p.send(2)
            r.request(1)
            p.complete()
            p.send(3)
            val q = SimplePublisher<Int>()
            val r2 = Recorder(1)
            q.subscribe(r2)
            r2.cancel()
            q.error(RuntimeException())
        }
        run {
            val cache = LruCache.builder<Int, String> { k -> "v$k" }.maxSize(1).build()
            cache.get(2); cache.get(3); cache.get(3); cache.evictAll()
        }
        run {
            val clock = ManualClock()
            val s = CachedSupplier.builder<Int> {
                RefreshResult.builder(1).staleTime(ManualClock.TIMES[clock.step + 1]).prefetchTime(null).build()
            }.clock(clock).build()
            s.get(); clock.step += 1; s.get()
        }
        run {
            val down = Recorder(0)
            val t = AddingTrailingDataSubscriber<Int>(down) { listOf(7, 8) }
            t.onSubscribe(UpstreamSubscription())
            down.request(1); t.onNext(5); t.onComplete(); down.request(5)
        }
    }

    fun ensure() {}
}

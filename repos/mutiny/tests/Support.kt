// Helpers shared by the Mutiny 3.3.2 tests.
package hunt.mutiny

import io.smallrye.mutiny.CompositeException
import io.smallrye.mutiny.helpers.HalfSerializer
import io.smallrye.mutiny.helpers.StrictMultiSubscriber
import io.smallrye.mutiny.helpers.Subscriptions
import io.smallrye.mutiny.helpers.queues.Queues
import io.smallrye.mutiny.operators.multi.processors.BroadcastProcessor
import io.smallrye.mutiny.operators.multi.processors.UnicastProcessor
import io.smallrye.mutiny.subscription.BackPressureFailure
import io.smallrye.mutiny.subscription.MultiSubscriber
import java.util.concurrent.Flow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** The failure the tests emit: no stack trace and no suppression list, so it is cheap to create inside the checker. */
class TestFailure : RuntimeException(null, null, false, false)

/**
 * `HalfSerializer`'s private completion marker, read once by reflection outside the checker,
 * so that [describe] can recognise it by identity.
 */
val COMPLETION_PLACEHOLDER: Throwable = HalfSerializer::class.java.getDeclaredField("COMPLETION_PLACEHOLDER")
    .apply { isAccessible = true }
    .get(null) as Throwable

/** Names a received failure by its type or identity, without reading its fields (some are Mutiny's static singletons). */
fun describe(t: Throwable): String = when {
    t is TestFailure -> "test"
    t === COMPLETION_PLACEHOLDER -> "placeholder"
    t === Subscriptions.TERMINATED -> "TERMINATED"
    t is CompositeException -> "composite"
    t is BackPressureFailure -> "backpressure"
    t is IllegalArgumentException -> "IAE"
    t is IllegalStateException -> "ISE"
    else -> "other"
}

/**
 * A downstream subscriber that records the signals it receives, e.g. `next(1),complete`.
 * It is thread-safe on its own (a monitor), so a concurrent delivery shows up as an extra or a wrong entry
 * in the log, not as a race inside the recorder.
 */
class Recorder : MultiSubscriber<Int> {
    @Volatile var subscription: Flow.Subscription? = null
    private var events = ""

    override fun onSubscribe(s: Flow.Subscription) {
        subscription = s
    }

    override fun onItem(item: Int) = record("next($item)")
    override fun onFailure(failure: Throwable) = record("error(" + describe(failure) + ")")
    override fun onCompletion() = record("complete")

    private fun record(e: String) {
        synchronized(this) { events = if (events.isEmpty()) e else "$events,$e" }
    }

    fun log(): String = synchronized(this) { events }
}

/** An upstream subscription that ignores requests and cancellation. */
class NoopSubscription : Flow.Subscription {
    override fun request(n: Long) {}
    override fun cancel() {}
}

/** Upstream subscriptions `A`, `B`, … that add up what they are asked for: [log] gives e.g. `A=1 B=0x` (`x` = cancelled). */
class UpstreamLog(count: Int) {
    private val requested = LongArray(count)
    private val cancelled = BooleanArray(count)

    fun subscription(id: Int): Flow.Subscription = Upstream(this, id)

    fun request(id: Int, n: Long) {
        synchronized(this) { requested[id] += n }
    }

    fun cancel(id: Int) {
        synchronized(this) { cancelled[id] = true }
    }

    fun log(): String = synchronized(this) {
        val sb = StringBuilder()
        for (i in requested.indices) {
            if (i > 0) sb.append(' ')
            sb.append('A' + i).append('=').append(requested[i])
            if (cancelled[i]) sb.append('x')
        }
        sb.toString()
    }
}

private class Upstream(private val log: UpstreamLog, private val id: Int) : Flow.Subscription {
    override fun request(n: Long) = log.request(id, n)
    override fun cancel() = log.cancel(id)
}

/** A publisher that never signals: the unused alternative of `switchOnEmpty`. */
class NeverPublisher : Flow.Publisher<Int> {
    override fun subscribe(subscriber: Flow.Subscriber<in Int>) {}
}

/**
 * Runs the code paths of the tests once, sequentially, before any model checker is attached:
 * class loading and static initialisers (Mutiny's sentinels, JCTools' field updaters, the string-concatenation
 * call sites) stay out of the explored executions.
 */
object MutinyWarmUp {
    init {
        check(describe(COMPLETION_PLACEHOLDER) == "placeholder")
        // HalfSerializer: item, completion, late failure; failure, late item; two failures.
        run {
            val r = Recorder(); val wip = AtomicInteger(); val c = AtomicReference<Throwable>()
            HalfSerializer.onNext(r, 1, wip, c)
            HalfSerializer.onComplete(r, wip, c)
            HalfSerializer.onError(r, TestFailure(), wip, c)
            val r2 = Recorder(); val wip2 = AtomicInteger(); val c2 = AtomicReference<Throwable>()
            HalfSerializer.onError(r2, TestFailure(), wip2, c2)
            HalfSerializer.onNext(r2, 1, wip2, c2)
            Subscriptions.addFailure(AtomicReference(TestFailure()), TestFailure())
            check(describe(CompositeException(TestFailure(), TestFailure())) == "composite")
            r.log(); r2.log()
        }
        // StrictMultiSubscriber: request, item, invalid request, completion.
        run {
            val r = Recorder()
            val s = StrictMultiSubscriber<Int>(r)
            s.onSubscribe(NoopSubscription())
            s.request(1)
            s.onItem(1)
            s.request(-1)
            s.onCompletion()
            val s2 = StrictMultiSubscriber<Int>(Recorder())
            s2.onSubscribe(NoopSubscription())
            s2.onCompletion()
            s2.request(-1)
        }
        // UnicastProcessor over the JCTools SPSC unbounded queue.
        run {
            val p = UnicastProcessor.create<Int>(Queues.createSpscUnboundedQueue(16), null)
            val r = Recorder()
            p.onNext(0)
            p.subscribe(r)
            r.subscription!!.request(1)
            p.onNext(1)
            r.subscription!!.request(2)
            p.onNext(2)
            p.onError(TestFailure())
            r.subscription!!.cancel()
            val p2 = UnicastProcessor.create<Int>(Queues.createSpscUnboundedQueue(16), null)
            val r2 = Recorder()
            p2.subscribe(r2)
            r2.subscription!!.cancel()
            p2.onNext(1)
            p2.onComplete()
            p2.subscribe(Recorder())
        }
        // BroadcastProcessor: item with and without demand, failure, late subscriber; completion, late subscriber.
        run {
            val p = BroadcastProcessor.create<Int>()
            val r = Recorder()
            p.subscribe(r)
            r.subscription!!.request(1)
            p.onNext(1)
            p.onNext(2)
            p.subscribe(Recorder())
            p.onError(TestFailure())
            p.subscribe(Recorder())
            val p2 = BroadcastProcessor.create<Int>()
            val r2 = Recorder()
            p2.subscribe(r2)
            r2.subscription!!.request(1)
            r2.subscription!!.cancel()
            p2.onComplete()
            p2.subscribe(Recorder())
        }
        // UpstreamLog.
        run {
            val u = UpstreamLog(2)
            u.subscription(0).request(1)
            u.subscription(1).cancel()
            check(u.log() == "A=1 B=0x")
        }
    }

    fun ensure() {}
}

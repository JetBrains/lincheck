// Helpers shared by the sink and disposable tests of reactor-core 3.8.8.
import org.reactivestreams.Subscription
import reactor.core.CoreSubscriber
import reactor.core.Disposables
import reactor.core.publisher.Sinks
import reactor.util.concurrent.Queues

/** The error every test emits: allocated once, outside the model checker. */
val BOOM: Throwable = RuntimeException("boom")

/**
 * A subscriber that records the signals it receives.
 * It is thread-safe on its own (a lock and a volatile field), so every race a checker reports is
 * inside reactor-core.
 *
 * @param initialRequest demand requested from `onSubscribe`; 0 leaves requesting to [request].
 * @param onNextHook called from `onNext`, after the element is recorded.
 */
class Recorder(
    private val initialRequest: Long = Long.MAX_VALUE,
    private val onNextHook: ((Int) -> Unit)? = null,
) : CoreSubscriber<Int> {
    @Volatile private var subscription: Subscription? = null
    private var events = ""
    private var terminalSignal = "active"

    override fun onSubscribe(s: Subscription) {
        subscription = s
        if (initialRequest > 0) s.request(initialRequest)
    }

    override fun onNext(t: Int) {
        synchronized(this) { events += "$t," }
        onNextHook?.invoke(t)
    }

    override fun onError(t: Throwable) {
        synchronized(this) {
            events += "error"
            terminalSignal = "error"
        }
    }

    override fun onComplete() {
        synchronized(this) {
            events += "complete"
            terminalSignal = "complete"
        }
    }

    fun request(n: Long) {
        subscription?.request(n)
    }

    fun cancel() {
        subscription?.cancel()
    }

    /** Everything received so far, e.g. `1,2,complete`. */
    fun log(): String = synchronized(this) { events }

    /** `active`, `error` or `complete`. */
    fun terminal(): String = synchronized(this) { terminalSignal }
}

/**
 * Runs the code paths of the tests once, sequentially, before any model checker is attached:
 * class loading and static initialisers (loggers, hooks, context-propagation detection) stay out of
 * the explored executions.
 */
object ReactorWarmUp {
    init {
        try {
            run {
                val sink = Sinks.many().multicast().directBestEffort<Int>()
                val first = Recorder()
                sink.asFlux().subscribe(first)
                sink.tryEmitNext(1)
                sink.tryEmitError(BOOM)
                sink.tryEmitComplete()
                sink.asFlux().subscribe(Recorder())
                first.cancel()
                val completed = Sinks.unsafe().many().multicast().directBestEffort<Int>()
                completed.tryEmitNext(1)
                completed.tryEmitComplete()
                completed.asFlux().subscribe(Recorder())
            }
            run {
                val sink = Sinks.many().unicast().onBackpressureError<Int>()
                val rec = Recorder(0)
                sink.tryEmitNext(0)
                sink.asFlux().subscribe(rec)
                sink.tryEmitNext(1)
                rec.request(1)
                sink.tryEmitNext(2)
                sink.tryEmitError(BOOM)
                rec.cancel()
                sink.tryEmitComplete()
                val cancelled = Sinks.many().unicast().onBackpressureError<Int>()
                val rec2 = Recorder()
                cancelled.asFlux().subscribe(rec2)
                rec2.cancel()
                cancelled.tryEmitNext(1)
                cancelled.tryEmitComplete()
            }
            run {
                val sink = Sinks.many().unicast().onBackpressureBuffer<Int>(Queues.unbounded<Int>(8).get())
                val rec = Recorder(0)
                sink.tryEmitNext(1)
                sink.asFlux().subscribe(rec)
                rec.request(1)
                rec.request(1)
                sink.tryEmitNext(2)
                sink.tryEmitComplete()
                rec.log()
            }
            run {
                val sink = Sinks.one<Int>()
                val early = Recorder(onNextHook = { sink.tryEmitValue(9) })
                sink.asMono().subscribe(early)
                sink.tryEmitValue(1)
                sink.tryEmitValue(2)
                sink.asMono().subscribe(Recorder())
                early.terminal()
            }
            run {
                val composite = Disposables.composite()
                val item = Disposables.single()
                composite.add(item)
                composite.size()
                composite.remove(item)
                composite.add(item)
                composite.dispose()
                composite.add(item)
                composite.isDisposed
            }
            run {
                val q = Queues.get<Int>(8).get()
                q.offer(1)
                q.poll()
            }
        } catch (t: Throwable) {
            println("ReactorWarmUp failed: $t")
        }
    }

    /** Triggers the initialiser above (once). */
    fun ensure() {}
}

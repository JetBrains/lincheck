// Helpers shared by the UnboundedProcessor tests of rsocket-core 1.1.5.
import io.netty.buffer.ByteBuf
import io.netty.buffer.UnpooledByteBufAllocator
import io.netty.buffer.UnpooledHeapByteBuf
import io.rsocket.internal.UnboundedProcessor
import org.reactivestreams.Subscription
import reactor.core.CoreSubscriber

/**
 * An empty heap buffer that carries an id and records its release instead of touching Netty's reference counter,
 * so the tests can tell which frame was delivered and which one was discarded.
 */
class Frame(val id: Int) : UnpooledHeapByteBuf(UnpooledByteBufAllocator.DEFAULT, 0, 0) {
    @Volatile var released = false

    override fun refCnt(): Int = if (released) 0 else 1

    override fun release(): Boolean {
        released = true
        return true
    }
}

/**
 * A subscriber that records the signals it receives; [log] renders them as e.g. `1,2,complete`.
 * It never requests by itself (the tests call `UnboundedProcessor.request`) and does not ask for fusion.
 * Its own state is guarded by a lock (and kept in an int array, so recording costs the checkers few events),
 * so every race a checker reports is inside rsocket-core.
 */
class FrameRecorder : CoreSubscriber<ByteBuf> {
    private val events = IntArray(8)
    private var count = 0

    override fun onSubscribe(s: Subscription) {}

    override fun onNext(t: ByteBuf) = record((t as Frame).id)

    override fun onError(t: Throwable) = record(ERROR)

    override fun onComplete() = record(COMPLETE)

    private fun record(event: Int) {
        synchronized(this) { events[count++] = event }
    }

    fun log(): String = synchronized(this) {
        val sb = StringBuilder()
        for (i in 0 until count) {
            when (val e = events[i]) {
                COMPLETE -> sb.append("complete")
                ERROR -> sb.append("error")
                else -> sb.append(e).append(',')
            }
        }
        sb.toString()
    }

    private companion object {
        const val COMPLETE = -1
        const val ERROR = -2
    }
}

/**
 * Runs the code paths of the tests once, sequentially, before any model checker is attached:
 * class loading and static initialisers (Netty, reactor `Queues`, the processor's lambdas) stay out of the explored
 * executions.
 */
object RSocketWarmUp {
    init {
        val r = FrameRecorder()
        val p = UnboundedProcessor()
        p.subscribe(r)
        p.tryEmitNormal(Frame(1))
        p.request(1)
        p.tryEmitPrioritized(Frame(2))
        p.request(Long.MAX_VALUE)
        p.tryEmitNormal(Frame(3))
        @Suppress("DEPRECATION") p.onComplete()
        p.tryEmitFinal(Frame(4))
        r.log()

        val cancelled = UnboundedProcessor()
        cancelled.subscribe(FrameRecorder())
        cancelled.tryEmitNormal(Frame(1))
        cancelled.cancel()
        cancelled.tryEmitNormal(Frame(2))

        val final = UnboundedProcessor()
        final.subscribe(FrameRecorder())
        final.tryEmitNormal(Frame(1))
        final.tryEmitFinal(Frame(2))
        final.request(Long.MAX_VALUE)
    }

    fun touch() {}
}

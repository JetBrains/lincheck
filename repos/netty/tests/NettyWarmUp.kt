// Netty 4.2.21.Final — shared test support.
import io.netty.util.AbstractReferenceCounted
import io.netty.util.AttributeKey
import io.netty.util.DefaultAttributeMap
import io.netty.util.Recycler
import io.netty.util.ReferenceCounted
import io.netty.util.concurrent.AbstractEventExecutor
import io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap
import io.netty.util.concurrent.DefaultPromise
import io.netty.util.concurrent.Future
import io.netty.util.concurrent.GenericFutureListener
import io.netty.util.concurrent.MpscIntQueue
import io.netty.util.internal.PlatformDependent
import java.util.concurrent.TimeUnit

/**
 * An [io.netty.util.concurrent.EventExecutor] that is never "in the event loop" and runs every task in the
 * calling thread: `DefaultPromise` then notifies its listeners inline, without thread-locals or a thread pool.
 */
class InlineEventExecutor : AbstractEventExecutor() {
    override fun inEventLoop(thread: Thread): Boolean = false
    override fun execute(command: Runnable) = command.run()
    override fun isShuttingDown(): Boolean = false
    override fun shutdownGracefully(quietPeriod: Long, timeout: Long, unit: TimeUnit): Future<*> =
        throw UnsupportedOperationException()
    override fun terminationFuture(): Future<*> = throw UnsupportedOperationException()
    @Deprecated("Deprecated in Java") override fun shutdown() {}
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = false
}

/** A pooled object; [inUse] lets a test detect that the pool handed the same instance to two holders at once. */
class PooledObject(val handle: Recycler.Handle<PooledObject>) {
    val inUse = java.util.concurrent.atomic.AtomicBoolean()
}

/** A reference-counted object whose deallocation does nothing. */
class CountedObject : AbstractReferenceCounted() {
    override fun deallocate() {}
    override fun touch(hint: Any?): ReferenceCounted = this
}

/**
 * Runs the static initialisers of the Netty classes under test (logger lookup, `Unsafe` probing, reflection)
 * once, on the JUnit thread, before the model checker starts, and prints which implementations Netty selected.
 */
object NettyWarmUp {
    init {
        val fixedMpsc = PlatformDependent.newFixedMpscQueue<Int>(2)
        fixedMpsc.offer(1); fixedMpsc.poll()
        val fixedMpmc = PlatformDependent.newFixedMpmcQueue<Int>(2)
        fixedMpmc.offer(1); fixedMpmc.poll()
        println(
            "NETTY_ENV hasUnsafe=${PlatformDependent.hasUnsafe()} hasVarHandle=${PlatformDependent.hasVarHandle()} " +
                "javaVersion=${PlatformDependent.javaVersion()} fixedMpsc=${fixedMpsc.javaClass.name} " +
                "fixedMpmc=${fixedMpmc.javaClass.name}"
        )

        val ints = MpscIntQueue.create(2, -1)
        ints.offer(1); ints.fill(1) { 2 }; ints.poll(); ints.drain(2) { }

        val recycler = object : Recycler<PooledObject>(4, false) {
            override fun newObject(handle: Recycler.Handle<PooledObject>): PooledObject = PooledObject(handle)
        }
        val pooled = recycler.get()
        pooled.handle.recycle(pooled)
        val again = recycler.get()
        (again.handle as Recycler.EnhancedHandle<PooledObject>).unguardedRecycle(again)

        val counted = CountedObject()
        counted.retain(); counted.release(2); counted.refCnt()
        try { counted.retain() } catch (e: RuntimeException) { }
        try { counted.release() } catch (e: RuntimeException) { }

        val promise = DefaultPromise<Int>(InlineEventExecutor())
        promise.addListener(GenericFutureListener<Future<Int>> { })
        promise.trySuccess(1); promise.cancel(false); promise.setUncancellable()
        promise.isDone; promise.isSuccess; promise.isCancelled; promise.getNow()
        val failed = DefaultPromise<Int>(InlineEventExecutor())
        failed.tryFailure(IllegalStateException("warm-up")); failed.cause()
        val cancelled = DefaultPromise<Int>(InlineEventExecutor())
        cancelled.cancel(false); cancelled.isCancelled

        val attributes = DefaultAttributeMap()
        val key = AttributeKey.valueOf<Int>("jmmhunt.warmup")
        attributes.attr(key).set(1); attributes.hasAttr(key); attributes.attr(key).compareAndSet(1, 2)
        attributes.attr(key).setIfAbsent(3); attributes.attr(key).getAndSet(null)

        val multimap = ConcurrentSkipListIntObjMultimap<Int>(-1)
        multimap.put(1, 1); multimap.put(2, 2); multimap.containsKey(1); multimap.remove(1, 1)
        multimap.pollCeilingEntry(1); multimap.pollFirstEntry(); multimap.isEmpty
    }

    fun touch() {}
}

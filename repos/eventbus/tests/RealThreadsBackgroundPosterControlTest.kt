// greenrobot/EventBus 3.3.1 — verifier's control for RealThreadsBackgroundPosterTest (F1 on real threads, no Lincheck).
// The same stimulus (two posting threads per poster, a waker that calls notifyAll() on the poster's queue, a real cached
// thread pool) drives, one after the other:
//   phase "original": the unmodified BackgroundPoster (BackgroundPoster.java:25-74),
//   phase "fixed": a copy whose only change is that a runner that found the queue empty clears executorRunning in the
//   same critical section and does not write it again (the `finally` write of line 70 stays for abnormal exits only).
// Both are driven the way EventBus.postToSubscription drives the bus's poster for a BACKGROUND subscriber on the main
// thread (EventBus.java:457-459): enqueue(subscription, event) with the bus's Subscription, PendingPost,
// PendingPostQueue, executor and invokeSubscriber. If overlaps and out-of-order deliveries come from the `finally`
// write, the fixed phase shows none. The test fails if the fixed phase shows any (the harness would be at fault).
package org.greenrobot.eventbus

import org.junit.Test
import java.util.SplittableRandom
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference

class CtlSeqEvent(@JvmField val poster: Int, @JvmField val seq: Long)

class CtlOrderCheckingSubscriber(posters: Int) {
    private val inside = AtomicInteger()
    private val insideThread = AtomicReference<String?>(null)
    private val lastSeq = AtomicLongArray(posters).also { for (i in 0 until posters) it.set(i, -1L) }
    val overlaps = AtomicLong()
    val outOfOrder = AtomicLong()
    val delivered = AtomicLong()
    val firstOverlap = AtomicReference<String?>(null)
    val firstOutOfOrder = AtomicReference<String?>(null)

    fun onEvent(e: CtlSeqEvent) {
        val me = Thread.currentThread().name
        val now = inside.incrementAndGet()
        val other = insideThread.getAndSet(me)
        if (now > 1) {
            overlaps.incrementAndGet()
            firstOverlap.compareAndSet(null, "event ${e.poster}/${e.seq} delivered on $me while $other was inside")
        }
        val prev = lastSeq.getAndAccumulate(e.poster, e.seq) { a, b -> if (a > b) a else b }
        if (e.seq < prev) {
            outOfOrder.incrementAndGet()
            firstOutOfOrder.compareAndSet(null, "poster ${e.poster}: event ${e.seq} delivered on $me after event $prev")
        }
        var i = 0
        while (i < 100) {
            Thread.onSpinWait()
            i++
        }
        delivered.incrementAndGet()
        insideThread.compareAndSet(me, null)
        inside.decrementAndGet()
    }
}

class CtlCountingPool(private val pool: ExecutorService) : AbstractExecutorService() {
    val submitted = AtomicLong()

    override fun execute(command: Runnable) {
        submitted.incrementAndGet()
        pool.execute(command)
    }

    override fun shutdown() = pool.shutdown()
    override fun shutdownNow(): MutableList<Runnable> = pool.shutdownNow()
    override fun isShutdown(): Boolean = pool.isShutdown
    override fun isTerminated(): Boolean = pool.isTerminated
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = pool.awaitTermination(timeout, unit)
}

/** BackgroundPoster.java (3.3.1, lines 25-74) with one change: no second write of executorRunning after a normal stop. */
private class CtlBackgroundPosterFixed(private val eventBus: EventBus) : Runnable {
    private val queue = PendingPostQueue()

    fun queueObject(): Any = queue

    @Volatile
    private var executorRunning = false

    fun enqueue(subscription: Subscription, event: Any) {
        val pendingPost = PendingPost.obtainPendingPost(subscription, event)
        synchronized(this) {
            queue.enqueue(pendingPost)
            if (!executorRunning) {
                executorRunning = true
                eventBus.getExecutorService().execute(this)
            }
        }
    }

    override fun run() {
        var stoppedUnderLock = false
        try {
            while (true) {
                var pendingPost: PendingPost? = queue.poll(1000)
                if (pendingPost == null) {
                    synchronized(this) {
                        pendingPost = queue.poll()
                        if (pendingPost == null) {
                            executorRunning = false
                            stoppedUnderLock = true
                        }
                    }
                    if (stoppedUnderLock) break
                }
                eventBus.invokeSubscriber(pendingPost!!)
            }
        } catch (e: InterruptedException) {
            // as in the original: stop
        } finally {
            if (!stoppedUnderLock) executorRunning = false
        }
    }
}

private class CtlLane(val id: Int, posters: Int, pool: ExecutorService, fixed: Boolean) {
    val subscriber = CtlOrderCheckingSubscriber(posters)
    val executor = CtlCountingPool(pool)
    val bus: EventBus = EventBus.builder().executorService(executor).build()
    val posted = AtomicLong()
    private val subscription = Subscription(
        subscriber,
        SubscriberMethod(
            CtlOrderCheckingSubscriber::class.java.getMethod("onEvent", CtlSeqEvent::class.java),
            CtlSeqEvent::class.java, ThreadMode.BACKGROUND, 0, false,
        ),
    )
    private val original: BackgroundPoster? = if (fixed) null else BackgroundPoster(bus)
    private val fixedPoster: CtlBackgroundPosterFixed? = if (fixed) CtlBackgroundPosterFixed(bus) else null
    val queue: Any = if (fixed) fixedPoster!!.queueObject() else {
        val f = BackgroundPoster::class.java.getDeclaredField("queue")
        f.isAccessible = true
        f.get(original)
    }

    fun post(e: CtlSeqEvent) {
        if (original != null) original.enqueue(subscription, e) else fixedPoster!!.enqueue(subscription, e)
    }
}

class RealThreadsBackgroundPosterControlTest {
    @Test
    fun originalThenFixed() {
        val original = phase("original", fixed = false, limitMs = 40_000L, stopAfterViolations = 10L)
        val fixed = phase("fixed", fixed = true, limitMs = 40_000L, stopAfterViolations = Long.MAX_VALUE)
        println("SUMMARY original violations=$original fixed violations=$fixed")
        check(fixed == 0L) { "the fixed copy showed $fixed violations: the harness, not line 70, would be at fault" }
    }

    private fun phase(name: String, fixed: Boolean, limitMs: Long, stopAfterViolations: Long): Long {
        val lanesN = 3
        val postersPerLane = 2
        val pool = Executors.newCachedThreadPool()
        val lanes = List(lanesN) { CtlLane(it, postersPerLane, pool, fixed) }
        val stop = AtomicBoolean()
        val threads = ArrayList<Thread>()
        for (lane in lanes) {
            for (p in 0 until postersPerLane) threads.add(Thread({ posterLoop(lane, p, stop) }, "$name-poster-${lane.id}-$p"))
        }
        threads.add(Thread({ wakerLoop(lanes, stop) }, "$name-waker"))
        val start = System.nanoTime()
        threads.forEach { it.start() }
        while (true) {
            Thread.sleep(200)
            val elapsed = (System.nanoTime() - start) / 1_000_000
            var v = 0L
            for (lane in lanes) v += lane.subscriber.overlaps.get() + lane.subscriber.outOfOrder.get()
            if (elapsed >= limitMs || v >= stopAfterViolations) break
        }
        stop.set(true)
        threads.forEach { it.join() }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline && lanes.any { it.subscriber.delivered.get() < it.posted.get() }) Thread.sleep(50)
        Thread.sleep(1500)
        var violations = 0L
        for (lane in lanes) {
            val s = lane.subscriber
            println(
                "$name lane ${lane.id}: posted=${lane.posted.get()} delivered=${s.delivered.get()} " +
                    "runnersSubmitted=${lane.executor.submitted.get()} overlaps=${s.overlaps.get()} outOfOrder=${s.outOfOrder.get()}"
            )
            s.firstOverlap.get()?.let { println("  first overlap: $it") }
            s.firstOutOfOrder.get()?.let { println("  first out of order: $it") }
            violations += s.overlaps.get() + s.outOfOrder.get()
        }
        println("$name elapsedMs=$elapsedMs violations=$violations")
        pool.shutdown()
        return violations
    }

    private fun posterLoop(lane: CtlLane, id: Int, stop: AtomicBoolean) {
        val rnd = SplittableRandom(31L * lane.id + id)
        var seq = 0L
        while (!stop.get()) {
            val burst = 1 + rnd.nextInt(3)
            for (k in 0 until burst) {
                lane.post(CtlSeqEvent(id, seq++))
                lane.posted.incrementAndGet()
            }
            val pause = rnd.nextInt(3000)
            var i = 0
            while (i < pause) {
                Thread.onSpinWait()
                i++
            }
        }
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun wakerLoop(lanes: List<CtlLane>, stop: AtomicBoolean) {
        val rnd = SplittableRandom(7L)
        while (!stop.get()) {
            for (lane in lanes) {
                val q = lane.queue
                synchronized(q) { (q as java.lang.Object).notifyAll() }
            }
            val pause = rnd.nextInt(500)
            var i = 0
            while (i < pause) {
                Thread.onSpinWait()
                i++
            }
        }
    }
}

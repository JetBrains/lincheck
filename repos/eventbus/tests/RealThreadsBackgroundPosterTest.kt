// greenrobot/EventBus 3.3.1 — verifier's check of F1 on real threads, without Lincheck: the unmodified BackgroundPoster
// of an EventBus, driven through the bus's public post(), with a real cached thread pool (Executors.newCachedThreadPool(),
// the type of the bus's default executor, EventBusBuilder.java:31) wrapped only to count the submitted runners.
//
// The race needs a runner that leaves its loop because the queue is empty (BackgroundPoster.java:55-62) at the moment
// another post takes the poster's lock, before the runner's `finally` write (lines 69-71). A runner leaves its loop only
// after queue.poll(1000) returned null, that is after a wait of up to one second with nothing posted
// (PendingPostQueue.java:49-54). To attempt the race thousands of times per second instead of once, a "waker" thread
// calls notifyAll() on the poster's PendingPostQueue (reached by reflection, nothing is written): a waiting runner returns
// from wait(1000) at once and finds the queue empty, a spurious wakeup that Object.wait allows and that takes the same
// path as the time-out. The library code is not changed.
//
// The subscriber checks the two promises of ThreadMode.BACKGROUND (ThreadMode.java:49-52, "a single background thread,
// that will deliver all its events sequentially"): never two calls at once (overlaps), and the events of each posting
// thread in the order they were posted (outOfOrder). The test fails when either happens.
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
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

class RtSeqEvent(@JvmField val poster: Int, @JvmField val seq: Long)

/** A BACKGROUND subscriber that records overlapping calls and events of one poster delivered out of order. */
class RtOrderCheckingSubscriber(posters: Int) {
    private val inside = AtomicInteger()
    private val insideThread = AtomicReference<String?>(null)
    private val lastSeq = AtomicLongArray(posters).also { for (i in 0 until posters) it.set(i, -1L) }
    val overlaps = AtomicLong()
    val outOfOrder = AtomicLong()
    val delivered = AtomicLong()
    val firstOverlap = AtomicReference<String?>(null)
    val firstOutOfOrder = AtomicReference<String?>(null)

    @Subscribe(threadMode = ThreadMode.BACKGROUND)
    fun onEvent(e: RtSeqEvent) {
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

/** Delegates to a real thread pool and counts the runners BackgroundPoster submits. */
class RtCountingPool(private val pool: ExecutorService) : AbstractExecutorService() {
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

/** One bus with its own BackgroundPoster, one subscriber, and the poster's queue for the waker. */
class RtLane(val id: Int, posters: Int, pool: ExecutorService) {
    val subscriber = RtOrderCheckingSubscriber(posters)
    val executor = RtCountingPool(pool)
    val bus: EventBus = EventBus.builder().executorService(executor).build()
    val posted = AtomicLong()
    val queue: Any

    init {
        bus.register(subscriber)
        val posterField = EventBus::class.java.getDeclaredField("backgroundPoster")
        posterField.isAccessible = true
        val poster = posterField.get(bus)
        val queueField = poster.javaClass.getDeclaredField("queue")
        queueField.isAccessible = true
        queue = queueField.get(poster)
    }
}

class RealThreadsBackgroundPosterTest {
    @Test
    fun realThreads() {
        val lanesN = 3
        val postersPerLane = 2
        val limitMs = 60_000L
        val pool = Executors.newCachedThreadPool()
        val lanes = List(lanesN) { RtLane(it, postersPerLane, pool) }
        val stop = AtomicBoolean()
        val threads = ArrayList<Thread>()
        for (lane in lanes) {
            for (p in 0 until postersPerLane) threads.add(Thread({ posterLoop(lane, p, stop) }, "poster-${lane.id}-$p"))
        }
        threads.add(Thread({ wakerLoop(lanes, stop) }, "waker"))
        println("CPUs=${Runtime.getRuntime().availableProcessors()} lanes=$lanesN postersPerLane=$postersPerLane limitMs=$limitMs")
        val start = System.nanoTime()
        threads.forEach { it.start() }
        while (true) {
            Thread.sleep(200)
            val elapsed = (System.nanoTime() - start) / 1_000_000
            var ov = 0L
            var oo = 0L
            for (lane in lanes) {
                ov += lane.subscriber.overlaps.get()
                oo += lane.subscriber.outOfOrder.get()
            }
            if (elapsed >= limitMs || (ov >= 3 && oo >= 3)) break
        }
        stop.set(true)
        threads.forEach { it.join() }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        // Let the runners deliver what is queued; each stops one second after its queue ran empty.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline && lanes.any { it.subscriber.delivered.get() < it.posted.get() }) Thread.sleep(50)
        Thread.sleep(1500)
        var violations = 0L
        for (lane in lanes) {
            val s = lane.subscriber
            println(
                "lane ${lane.id}: posted=${lane.posted.get()} delivered=${s.delivered.get()} " +
                    "runnersSubmitted=${lane.executor.submitted.get()} overlaps=${s.overlaps.get()} outOfOrder=${s.outOfOrder.get()}"
            )
            s.firstOverlap.get()?.let { println("  first overlap: $it") }
            s.firstOutOfOrder.get()?.let { println("  first out of order: $it") }
            violations += s.overlaps.get() + s.outOfOrder.get()
        }
        println("elapsedMs=$elapsedMs violations=$violations")
        pool.shutdown()
        check(violations == 0L) {
            "ThreadMode.BACKGROUND delivered events concurrently or out of order on real threads: $violations violations"
        }
    }

    private fun posterLoop(lane: RtLane, id: Int, stop: AtomicBoolean) {
        val rnd = SplittableRandom(31L * lane.id + id)
        var seq = 0L
        while (!stop.get()) {
            val burst = 1 + rnd.nextInt(3)
            for (k in 0 until burst) {
                lane.bus.post(RtSeqEvent(id, seq++))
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
    private fun wakerLoop(lanes: List<RtLane>, stop: AtomicBoolean) {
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

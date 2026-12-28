// greenrobot/EventBus 3.3.1 (org.greenrobot:eventbus-java) — fixtures shared by the tests:
// a manual executor that stands in for the bus's thread pool, a silent logger, events and subscribers.
// The fixtures' own bookkeeping uses atomics only, so it adds no monitors to the explored executions,
// and strings are built with explicit StringBuilder calls (no invokedynamic string concatenation inside operations).
package hunt.eventbus

import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Logger
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.SubscriberMethod
import org.greenrobot.eventbus.ThreadMode
import org.greenrobot.eventbus.meta.SubscriberInfo
import org.greenrobot.eventbus.meta.SubscriberInfoIndex
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.logging.Level

/**
 * Executor whose tasks run only when a test operation calls [runNext], on the calling thread,
 * the way a worker of the bus's cached thread pool would run them.
 */
class ManualExecutor : AbstractExecutorService() {
    private val slots = AtomicReferenceArray<Runnable?>(SLOTS)

    override fun execute(command: Runnable) {
        for (i in 0 until SLOTS) {
            if (slots.compareAndSet(i, null, command)) return
        }
        throw IllegalStateException("ManualExecutor is full")
    }

    /** Takes one submitted task and runs it on the calling thread; `false` if there is none. */
    fun runNext(): Boolean {
        for (i in 0 until SLOTS) {
            val task = slots.get(i)
            if (task != null && slots.compareAndSet(i, task, null)) {
                task.run()
                return true
            }
        }
        return false
    }

    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = java.util.ArrayList()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true

    private companion object {
        const val SLOTS = 8
    }
}

class SilentLogger : Logger {
    override fun log(level: Level?, msg: String?) {}
    override fun log(level: Level?, msg: String?, th: Throwable?) {}
}

/**
 * Builds a bus whose background and async deliveries run on [executor]; no logging, no `NoSubscriberEvent`,
 * a subscriber exception is rethrown (none of the test subscribers throws), and handlers come from [TestIndex].
 */
fun quietBus(executor: ManualExecutor, eventInheritance: Boolean = true): EventBus =
    EventBus.builder()
        .executorService(executor)
        .eventInheritance(eventInheritance)
        .logger(SilentLogger())
        .logNoSubscriberMessages(false)
        .sendNoSubscriberEvent(false)
        .throwSubscriberException(true)
        .addIndex(TestIndex())
        .build()

/**
 * Subscriber index with the handlers of the test subscribers, precomputed when the bus is built.
 *
 * Why not the default reflection lookup: inside the analysed code Lincheck replaces the identity hash code of every
 * object, `Class` objects included, by a constant, so the bus's maps keyed by `Class` (subscriptions by event type,
 * the static SubscriberMethodFinder.METHOD_CACHE) cannot find entries put before the run (a known checker gap, e.g.
 * easyexcel G1). The tests therefore register inside the run; this index keeps that registration free of the
 * reflection and annotation parsing of SubscriberMethodFinder.findUsingReflectionInSingleClass (lines 150-195): it
 * plays the part of the index the EventBus annotation processor generates (EventBusBuilder.addIndex), and its lookup
 * compares classes by reference.
 */
class TestIndex : SubscriberInfoIndex {
    private val infos = arrayOf(
        info(BackgroundRecorder::class.java, "onEvent", NumberEvent::class.java, ThreadMode.BACKGROUND, false),
        info(AsyncRecorder::class.java, "onEvent", NumberEvent::class.java, ThreadMode.ASYNC, false),
        info(StickyListener::class.java, "onSticky", StickyEvent::class.java, ThreadMode.POSTING, true),
        PrecomputedInfo(
            Listener::class.java,
            arrayOf(
                method(Listener::class.java, "onBase", BaseEvent::class.java, ThreadMode.POSTING, false),
                method(Listener::class.java, "onChild", ChildEvent::class.java, ThreadMode.POSTING, false),
            ),
        ),
    )

    override fun getSubscriberInfo(subscriberClass: Class<*>): SubscriberInfo? {
        for (info in infos) {
            if (info.subscriberClass === subscriberClass) return info
        }
        return null
    }

    private class PrecomputedInfo(
        private val cls: Class<*>,
        private val handlers: Array<SubscriberMethod>,
    ) : SubscriberInfo {
        override fun getSubscriberClass(): Class<*> = cls
        override fun getSubscriberMethods(): Array<SubscriberMethod> = handlers
        override fun getSuperSubscriberInfo(): SubscriberInfo? = null
        override fun shouldCheckSuperclass(): Boolean = false
    }

    private companion object {
        fun method(c: Class<*>, name: String, eventType: Class<*>, mode: ThreadMode, sticky: Boolean) =
            SubscriberMethod(c.getMethod(name, eventType), eventType, mode, 0, sticky)

        fun info(c: Class<*>, name: String, eventType: Class<*>, mode: ThreadMode, sticky: Boolean): SubscriberInfo =
            PrecomputedInfo(c, arrayOf(method(c, name, eventType, mode, sticky)))
    }
}

class NumberEvent(val id: Int)

/** Records the order of its BACKGROUND deliveries and the largest number of handler calls running at once. */
class BackgroundRecorder {
    private val inside = AtomicInteger()
    private val maxInside = AtomicInteger()
    private val count = AtomicInteger()
    private val order = AtomicIntegerArray(8)

    @Subscribe(threadMode = ThreadMode.BACKGROUND)
    fun onEvent(event: NumberEvent) {
        val now = inside.incrementAndGet()
        while (true) {
            val max = maxInside.get()
            if (now <= max || maxInside.compareAndSet(max, now)) break
        }
        order.set(count.getAndIncrement(), event.id)
        inside.decrementAndGet()
    }

    /** `order=1,2,3 maxParallel=1`: the delivery order and the most handler calls that overlapped. */
    fun report(): String {
        val sb = StringBuilder("order=")
        val n = count.get()
        for (i in 0 until n) {
            if (i > 0) sb.append(',')
            sb.append(order.get(i))
        }
        sb.append(" maxParallel=").append(maxInside.get())
        return sb.toString()
    }
}

/** Counts its ASYNC deliveries per event id. */
class AsyncRecorder {
    private val counts = AtomicIntegerArray(8)

    @Subscribe(threadMode = ThreadMode.ASYNC)
    fun onEvent(event: NumberEvent) {
        counts.incrementAndGet(event.id)
    }

    fun count(id: Int): Int = counts.get(id)
}

open class BaseEvent {
    /** Handlers that received this event, in delivery order; POSTING handlers run on the posting thread only. */
    val receivers = java.util.ArrayList<String>()

    fun receiversString(): String {
        val sb = StringBuilder()
        for (i in 0 until receivers.size) {
            if (i > 0) sb.append(',')
            sb.append(receivers[i])
        }
        return sb.toString()
    }
}

class ChildEvent : BaseEvent()

/** A subscriber with one POSTING handler for the event class and one for its superclass. */
class Listener(name: String) {
    private val baseTag = "$name.base"
    private val childTag = "$name.child"

    @Subscribe
    fun onBase(event: BaseEvent) {
        event.receivers.add(baseTag)
    }

    @Subscribe
    fun onChild(event: ChildEvent) {
        event.receivers.add(childTag)
    }
}

class StickyEvent(val id: Int)

/** A sticky POSTING subscriber; records the ids it received, in order (from `register` or from `post`). */
class StickyListener {
    private val count = AtomicInteger()
    private val ids = AtomicIntegerArray(8)

    @Subscribe(sticky = true)
    fun onSticky(event: StickyEvent) {
        ids.set(count.getAndIncrement(), event.id)
    }

    fun report(): String {
        val sb = StringBuilder()
        val n = count.get()
        for (i in 0 until n) {
            if (i > 0) sb.append(',')
            sb.append(ids.get(i))
        }
        return sb.toString()
    }
}

/**
 * Sequential specification of the background-delivery tests: every event posted from the main thread is delivered
 * once, in posting order, and never while another BACKGROUND handler call is running
 * (ThreadMode.java:49-52: "EventBus uses a single background thread, that will deliver all its events
 * sequentially"). `register` runs only in the initial part, `drain` only in the post part, after every task has run.
 */
class BackgroundDeliverySpec {
    private val posted = StringBuilder()

    fun post(id: Int) {
        if (posted.isNotEmpty()) posted.append(',')
        posted.append(id)
    }

    fun work() {}

    fun register() {}

    fun drain(): String = "order=$posted maxParallel=1"
}

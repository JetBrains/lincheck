// ThingsBoard master @03fddb46 — fakes for testing TbActorMailbox (common/actor) at the class level.
// Same package as the mailbox: its Dispatcher is package-private.
package org.thingsboard.server.actors

import org.thingsboard.server.common.data.EntityType
import org.thingsboard.server.common.msg.MsgType
import org.thingsboard.server.common.msg.TbActorMsg
import org.thingsboard.server.common.msg.TbActorStopReason
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.function.Predicate

/**
 * The dispatcher's executor: execute() only queues the task; runAll() runs the queued tasks on the calling thread
 * until none is left (a task may queue more). Test threads that call runAll() play the dispatcher's pool threads.
 */
class ManualExecutor : AbstractExecutorService() {
    private val tasks = ConcurrentLinkedQueue<Runnable>()

    override fun execute(command: Runnable) {
        tasks.add(command)
    }

    fun runAll() {
        while (true) {
            val task = tasks.poll() ?: return
            task.run()
        }
    }

    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = ArrayList()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
}

/** How often each message value was processed by the actor or handed to onTbActorStopped. Lock-free on purpose. */
class Delivery {
    val processed = AtomicIntegerArray(8)
    val stopped = AtomicIntegerArray(8)

    fun describe(told: AtomicIntegerArray): String {
        val p = StringBuilder()
        val s = StringBuilder()
        val lost = StringBuilder()
        for (v in 0 until 8) {
            repeat(processed.get(v)) { p.append(v).append(' ') }
            repeat(stopped.get(v)) { s.append(v).append(' ') }
            repeat(told.get(v) - processed.get(v) - stopped.get(v)) { lost.append(v).append(' ') }
        }
        return "processed=[${p.toString().trim()}] stopped=[${s.toString().trim()}] lost=[${lost.toString().trim()}]"
    }
}

/** A message whose onTbActorStopped records the stop, as the rule-engine messages fail their callback there. */
class TestMsg(private val v: Int, private val delivery: Delivery) : TbActorMsg {
    val value: Int get() = v
    override fun getMsgType(): MsgType = MsgType.QUEUE_TO_RULE_ENGINE_MSG
    override fun onTbActorStopped(reason: TbActorStopReason?) {
        delivery.stopped.incrementAndGet(v)
    }
}

class RecordingActor(private val delivery: Delivery) : TbActor {
    override fun process(msg: TbActorMsg): Boolean {
        delivery.processed.incrementAndGet((msg as TestMsg).value)
        return true
    }

    override fun getActorRef(): TbActorRef? = null
}

class TestActorId : TbActorId {
    override fun getEntityType(): EntityType = EntityType.DEVICE
}

/** The mailbox calls its system only on failures (init retry, stop on an Error): none happens in the tests. */
class UnusedActorSystem : TbActorSystem {
    override fun getScheduler(): ScheduledExecutorService = throw UnsupportedOperationException()
    override fun createDispatcher(dispatcherId: String, executor: ExecutorService) = throw UnsupportedOperationException()
    override fun destroyDispatcher(dispatcherId: String) = throw UnsupportedOperationException()
    override fun getActor(actorId: TbActorId): TbActorRef = throw UnsupportedOperationException()
    override fun createRootActor(dispatcherId: String, creator: TbActorCreator): TbActorRef = throw UnsupportedOperationException()
    override fun createChildActor(dispatcherId: String, creator: TbActorCreator, parent: TbActorId): TbActorRef = throw UnsupportedOperationException()
    override fun tell(target: TbActorId, actorMsg: TbActorMsg) = throw UnsupportedOperationException()
    override fun tellWithHighPriority(target: TbActorId, actorMsg: TbActorMsg) = throw UnsupportedOperationException()
    override fun stop(actorRef: TbActorRef) = throw UnsupportedOperationException()
    override fun stop(actorId: TbActorId) = throw UnsupportedOperationException()
    override fun stop() = throw UnsupportedOperationException()
    override fun broadcastToChildren(parent: TbActorId, msg: TbActorMsg) = throw UnsupportedOperationException()
    override fun broadcastToChildren(parent: TbActorId, msg: TbActorMsg, highPriority: Boolean) = throw UnsupportedOperationException()
    override fun broadcastToChildren(parent: TbActorId, childFilter: Predicate<TbActorId>, msg: TbActorMsg) = throw UnsupportedOperationException()
    override fun broadcastToChildren(parent: TbActorId, childFilter: Predicate<TbActorId>, msg: TbActorMsg, highPriority: Boolean) = throw UnsupportedOperationException()
    override fun filterChildren(parent: TbActorId, childFilter: Predicate<TbActorId>): List<TbActorId> = throw UnsupportedOperationException()
}

fun newMailbox(delivery: Delivery, executor: ManualExecutor): TbActorMailbox =
    TbActorMailbox(UnusedActorSystem(), TbActorSystemSettings(5, 1, 1), TestActorId(), null,
        RecordingActor(delivery), Dispatcher("test", executor))

/** Loads and links the mailbox code (and SLF4J's no-op logger) outside the checkers. */
fun warmUpMailbox() {
    val delivery = Delivery()
    val executor = ManualExecutor()
    val mailbox = newMailbox(delivery, executor)
    mailbox.initActor()
    mailbox.tell(TestMsg(1, delivery))
    mailbox.tellWithHighPriority(TestMsg(1, delivery))
    executor.runAll()
    mailbox.destroy(null)
    mailbox.tell(TestMsg(1, delivery))
    executor.runAll()
}

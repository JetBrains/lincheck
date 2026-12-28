// ThingsBoard master @03fddb46 — fakes for testing TbMsgPackProcessingContext (application, rule-engine consumer).
import org.thingsboard.server.common.data.id.TenantId
import org.thingsboard.server.common.msg.queue.RuleEngineException
import org.thingsboard.server.gen.transport.TransportProtos
import org.thingsboard.server.queue.common.TbProtoQueueMsg
import org.thingsboard.server.service.queue.TbMsgPackProcessingContext
import org.thingsboard.server.service.queue.processing.TbRuleEngineProcessingResult
import org.thingsboard.server.service.queue.processing.TbRuleEngineSubmitStrategy
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer

typealias PackMsg = TbProtoQueueMsg<TransportProtos.ToRuleEngineMsg>

/**
 * The BURST submit strategy as far as the context sees it: getPendingMap() returns a fresh map of the pack
 * (AbstractTbRuleEngineSubmitStrategy.java:33-35) and onSuccess does nothing (BurstTbRuleEngineSubmitStrategy.java:27-29).
 * The messages carry no payload (null value): the context never reads it.
 */
class BurstLikeSubmitStrategy(private val ids: Array<UUID>) : TbRuleEngineSubmitStrategy {
    override fun getPendingMap(): ConcurrentMap<UUID, PackMsg> {
        val map = ConcurrentHashMap<UUID, PackMsg>()
        for (id in ids) map[id] = PackMsg(id, null)
        return map
    }

    override fun onSuccess(id: UUID) {}
    override fun init(msgs: List<PackMsg>) = throw UnsupportedOperationException()
    override fun submitAttempt(msgConsumer: BiConsumer<UUID, PackMsg>) = throw UnsupportedOperationException()
    override fun update(reprocessMap: ConcurrentMap<UUID, PackMsg>) = throw UnsupportedOperationException()
    override fun stop() {}
}

/** A pack of two messages, with ids whose hash codes are 2 and 3. */
class Pack {
    val ids = arrayOf(UUID(0L, 2L), UUID(0L, 3L))
    private val tenant = TenantId(UUID(0L, 4L))
    val ctx = TbMsgPackProcessingContext("HighPriority", BurstLikeSubmitStrategy(ids), true)

    /** TbMsgPackCallback.onSuccess (TbMsgPackCallback.java:41-47). */
    fun success(i: Int) = ctx.onSuccess(ids[i])

    /** TbMsgPackCallback.onFailure for an ordinary failure (TbMsgPackCallback.java:59-69). */
    fun failure(i: Int) = ctx.onFailure(tenant, ids[i], RuleEngineException("rule node failed"))

    /**
     * The consumer thread (TbRuleEngineQueueConsumerManager.java:131-133): once the latch is open it builds the
     * processing result; isSuccess() means "commit the pack", otherwise the failed messages are retried
     * (TbRuleEngineProcessingStrategyFactory.java:74-76, 92-93). A latch that is still closed means the pack is in flight.
     */
    fun analyze(): String {
        if (!ctx.await(0, TimeUnit.MILLISECONDS)) return "in flight"
        val result = TbRuleEngineProcessingResult("HighPriority", false, ctx)
        if (result.isSuccess) return "commit"
        val failed = StringBuilder()
        for (i in ids.indices) if (result.failedMap.containsKey(ids[i])) failed.append(i).append(' ')
        return "retry failed=[${failed.toString().trim()}]"
    }
}

/** Loads and links the context code outside the checkers. */
fun warmUpPack() {
    val pack = Pack()
    pack.failure(0)
    pack.success(1)
    pack.analyze()
}

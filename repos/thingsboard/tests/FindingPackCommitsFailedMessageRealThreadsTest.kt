// ThingsBoard master @03fddb46 — F2 on real threads, without Lincheck (verifier's test).
// TbMsgPackProcessingContext.onFailure decrements the pending count (TbMsgPackProcessingContext.java:83) before it
// puts the message into failedMap (line 84). If another message's onSuccess takes the count to 0 in between, it opens
// the latch (lines 69, 73-75) and the consumer builds a successful result from two empty maps
// (TbRuleEngineProcessingResult.java:30): the pack is committed although one of its messages failed.
//
// Each trial is a fresh pack of three messages; message 2 completed earlier (so successMap already has its table).
// Thread "failer" fails message 0; thread "succeeder" completes message 1 as soon as it sees message 0 leave
// pendingMap (line 81), so the two decrements come in the order of the bug; the test thread is the consumer: it waits
// for the latch and builds TbRuleEngineProcessingResult (TbRuleEngineQueueConsumerManager.java:131-133). realThreads()
// polls await(0); realThreadsBlockingAwait() blocks in await(2000 ms) as the consumer does with the default pack
// processing timeout, and is woken by the countDown. No library code is changed and nothing pauses a thread on
// purpose: whatever delays the failer inside its two-statement window comes from the machine and the JVM.
// The failure's exception is created before the trial, so the failer allocates nothing before its window
// (the exception's stack trace would otherwise dominate its time).
import org.junit.Test
import org.thingsboard.server.common.data.id.TenantId
import org.thingsboard.server.common.msg.queue.RuleEngineException
import org.thingsboard.server.service.queue.TbMsgPackProcessingContext
import org.thingsboard.server.service.queue.processing.TbRuleEngineProcessingResult
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FindingPackCommitsFailedMessageRealThreadsTest {
    private class Trial {
        val ids = arrayOf(UUID(0L, 2L), UUID(0L, 3L), UUID(0L, 4L))
        val tenant = TenantId(UUID(0L, 5L))
        val error = RuleEngineException("rule node failed")
        val ctx = TbMsgPackProcessingContext("HighPriority", BurstLikeSubmitStrategy(ids), true)

        init {
            ctx.onSuccess(ids[2])
        }
    }

    @Volatile private var trial: Trial? = null
    @Volatile private var stop = false
    private val round = AtomicInteger()
    private val done = AtomicInteger()

    private fun awaitRound(r: Int) {
        var n = 0
        while (round.get() < r && !stop) {
            if (++n > 1000) Thread.yield() else Thread.onSpinWait()
        }
    }

    private fun worker(body: (Trial) -> Unit) = Thread {
        var r = 0
        while (true) {
            awaitRound(++r)
            if (stop) return@Thread
            body(trial!!)
            done.incrementAndGet()
        }
    }.apply { isDaemon = true; start() }

    @Test fun realThreads() = stress { ctx ->
        var n = 0
        while (!ctx.await(0, TimeUnit.MILLISECONDS)) {
            if (++n > 1000) Thread.yield() else Thread.onSpinWait()
        }
    }

    @Test fun realThreadsBlockingAwait() = stress { ctx ->
        check(ctx.await(2000, TimeUnit.MILLISECONDS)) { "the pack timed out" }
    }

    private fun stress(awaitPack: (TbMsgPackProcessingContext) -> Unit) {
        val failer = worker { t -> t.ctx.onFailure(t.tenant, t.ids[0], t.error) }
        val succeeder = worker { t ->
            var n = 0
            while (t.ctx.pendingMap.containsKey(t.ids[0])) {
                if (++n > 1000) Thread.yield() else Thread.onSpinWait()
            }
            t.ctx.onSuccess(t.ids[1])
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        var trials = 0
        var commits = 0
        var retries = 0
        var firstCommit = -1
        while (System.nanoTime() < deadline && trials < 5_000_000) {
            val t = Trial()
            trial = t
            val r = ++trials
            round.set(r)
            awaitPack(t.ctx)
            val result = TbRuleEngineProcessingResult("HighPriority", false, t.ctx)
            val commit = result.isSuccess
            while (done.get() < 2 * r) Thread.onSpinWait()
            check(t.ctx.failedMap.containsKey(t.ids[0])) { "message 0 is not in failedMap after the trial" }
            if (commit) {
                commits++
                if (firstCommit < 0) firstCommit = r
            } else {
                retries++
            }
        }
        stop = true
        failer.join(5000)
        succeeder.join(5000)
        println("trials=$trials commit=$commits (first at trial $firstCommit) retry=$retries")
        if (commits > 0) {
            throw AssertionError(
                "the consumer committed $commits of $trials packs although message 0 failed (it was in failedMap " +
                    "once both callbacks had returned)"
            )
        }
    }
}

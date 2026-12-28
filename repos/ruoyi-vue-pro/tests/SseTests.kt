// YunaiV/ruoyi-vue-pro @ 8a50856 — the SSE push channel of yudao-spring-boot-starter-websocket:
// cn.iocoder.yudao.framework.sse.core.session.SseEmitterSessionManager (connection index: changes under one lock,
// lock-free queries, a volatile shutdown flag checked before and after registration, replacement of the connection
// of the same clientId) and cn.iocoder.yudao.framework.sse.core.session.SseConnection (per-connection send lock with
// a timed tryLock, CAS "closed" flag, "no event after the close event").
import cn.iocoder.yudao.framework.sse.core.session.SseCloseReasonEnum
import cn.iocoder.yudao.framework.sse.core.session.SseConnection
import cn.iocoder.yudao.framework.sse.core.session.SseEmitterSessionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import org.springframework.web.servlet.mvc.method.annotation.recordingEmitter
import org.springframework.web.servlet.mvc.method.annotation.summarize

/**
 * One manager and two connections A (index 0) and B (index 1) of the same user and the same clientId, as one browser
 * tab that reconnects (SseController.connect, lines 72-73: tenantId, userType, userId and clientId of the login user).
 * Every emitter writes into a recording handler instead of an HTTP response.
 */
abstract class SseTestBase(private val sendTimeoutMillis: Long = SEND_TIMEOUT_MILLIS) {
    private val logs = arrayOf(ArrayList<String>(), ArrayList<String>())
    protected val manager = SseEmitterSessionManager(sendTimeoutMillis)
    protected val connections = arrayOf(newConnection(logs[0]), newConnection(logs[1]))

    private fun newConnection(log: MutableList<String>) =
        SseConnection(recordingEmitter(log), 1L, 2, 3L, "tab-1", null)

    /** SseController.connect registers the new connection (line 105). */
    protected fun doRegister(i: Int): Boolean = manager.register(connections[i])

    /**
     * SseController.connect from the registration on (lines 105-110): a connection the manager refuses is marked
     * closed and its emitter completed by the controller (the client gets HTTP 503).
     */
    protected fun doConnect(i: Int): Boolean {
        val connection = connections[i]
        if (!manager.register(connection)) {
            connection.markClosed()
            connection.emitter.complete()
            return false
        }
        return true
    }

    /** The application stops: SseHeartbeatScheduler.stop (line 69) shuts the manager down. */
    protected fun doShutdown() = manager.shutdown()

    /** A business event to this connection, as SseMessageSender.send does it (line 158); returns the SendResult. */
    protected fun doSend(i: Int): String =
        connections[i].send(SseEmitter.event().name("msg").data("x"), sendTimeoutMillis).name

    /** The client closes its connection through POST /infra/sse/close (SseController.close, line 146). */
    protected fun doClientClose(i: Int) = manager.close(connections[i], SseCloseReasonEnum.CLIENT_CLOSE)

    /** Connections left in the index, and what each client received on its stream. */
    protected fun doState(): String =
        "n=" + manager.connectionCount + " A=[" + summarize(logs[0]) + "] B=[" + summarize(logs[1]) + "]"

    /**
     * What the class promises about one stream, with the documented timeout paths normalised away
     * (SseConnection.java:153-157: a close that times out on the send lock completes without the close event;
     * line 43: a send that times out is SKIPPED): `bad` if any event follows the close event or the completion,
     * else `closed` once the emitter is completed, else `open`.
     */
    protected fun health(i: Int): String {
        val log = logs[i]
        var closeSent = false
        var completed = false
        var bad = false
        for (k in 0 until log.size) {
            val chunk = log[k]
            if (chunk.startsWith("event:")) {
                if (closeSent || completed) bad = true
                if (chunk.startsWith("event:close")) closeSent = true
            } else if (chunk == "<complete>" || chunk == "<error>") {
                completed = true
            }
        }
        return if (bad) "bad" else if (completed) "closed" else "open"
    }

    /** Whether the business event of [doSend] reached connection i's stream. */
    protected fun msgDelivered(i: Int): String {
        val log = logs[i]
        for (k in 0 until log.size) if (log[k].startsWith("event:msg")) return "yes"
        return "no"
    }

    /** Connections left in the index (by id and by user) and the health of both streams. */
    protected fun doCheck(): String =
        "n=" + manager.connectionCount + " u=" + manager.getConnectionList(1L, 2, 3L).size +
            " A=" + health(0) + " B=" + health(1)

    protected fun settings(
        invocations: Int = 5000,
        scenario: org.jetbrains.lincheck.datastructures.DSLScenarioBuilder.() -> Unit
    ) =
        LincheckSettings {
            modelChecking {
                loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
            }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = invocations
                minimizeFailedScenario = false
                addCustomScenario(scenario)
            }
        }

    companion object {
        const val SEND_TIMEOUT_MILLIS = 1000L

        init {
            // Class initialisation (SLF4J loggers, hutool's IdUtil, Spring's SseEmitter and MediaType, the enum)
            // outside the analysed executions.
            val m = SseEmitterSessionManager(SEND_TIMEOUT_MILLIS)
            val log = ArrayList<String>()
            val c = SseConnection(recordingEmitter(log), 9L, 1, 9L, "init", null)
            m.register(c)
            c.send(SseEmitter.event().name("msg").data("x"), SEND_TIMEOUT_MILLIS)
            m.close(c, SseCloseReasonEnum.CLIENT_CLOSE)
            m.shutdown()
            summarize(log)
        }
    }
}

/**
 * SseEmitterSessionManager: tab-1's connection A is registered; the tab reconnects (B, same clientId) while the
 * application shuts down. Sequentially either B replaces A and is then closed by the shutdown
 * (register(B) = true; A gets close(REPLACED), B gets close(SHUTDOWN)), or the shutdown closes A and B is refused
 * (register(B) = false; A gets close(SHUTDOWN), B gets nothing). Both leave no connection in the index.
 */
class SseSessionManagerTest : SseTestBase() {
    @Operation fun register(i: Int): Boolean = doRegister(i)
    @Operation fun shutdown() = doShutdown()
    @Operation fun state(): String = doState()

    private fun options() = settings {
        initial { actor(SseSessionManagerTest::register, 0) }
        parallel {
            thread { actor(SseSessionManagerTest::register, 1) }
            thread { actor(SseSessionManagerTest::shutdown) }
        }
        post { actor(SseSessionManagerTest::state) }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * SseEmitterSessionManager, what it promises: the same race as [SseSessionManagerTest] with the controller's handling
 * of a refused connection (SseController.java:105-110) and without the close reasons. Sequentially, in both orders,
 * no connection is left in the index (by id or by user), both streams are completed, and no event follows a close.
 * State: "n=0 u=0 A=closed B=closed"; connect(B) may be true or false.
 */
class SseSessionManagerLeakTest : SseTestBase() {
    @Operation fun connect(i: Int): Boolean = doConnect(i)
    @Operation fun shutdown() = doShutdown()
    @Operation fun check(): String = doCheck()

    // 1000 invocations: with 5000, classic and jmm timed out after 120 s and sc's hang detector fired inside the
    // checker's own consistency check (logs of that run: out/logs-first/).
    private fun options(invocations: Int = 1000) = settings(invocations) {
        initial { actor(SseSessionManagerLeakTest::connect, 0) }
        parallel {
            thread { actor(SseSessionManagerLeakTest::connect, 1) }
            thread { actor(SseSessionManagerLeakTest::shutdown) }
        }
        post { actor(SseSessionManagerLeakTest::check) }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    // classic with 200 invocations, run with bin/hunt-run after classic timed out with 1000 (and sc/jmm reported
    // the checker's own slowness as a hang): a partial sweep of the interleavings, not an exhaustive one.
    @Test fun classicShort() = Lincheck.runConcurrentTest(options(200), this::class.java)
}

/**
 * SseConnection, what it promises: "close 事件与 complete 在发送锁内完成，之后不会再发送其他事件"
 * (SseEmitterSessionManager.java:181) and "获得锁后再次检查：等待锁期间连接可能已关闭，保证 close 事件之后不会再发送其他事件"
 * (SseConnection.java:136). A business event is sent to registered connection A while the client closes A.
 * send returns "sent" (SUCCESS) or "not sent" (FAILED, or SKIPPED after a send-lock timeout); the check reports
 * whether the event reached A's stream and the stream's [health]. Sequentially: send first gives
 * "sent" and msg=yes, close first gives "not sent" and msg=no; both give "n=0 u=0 A=closed".
 * The send timeout is 0 ms: every contended tryLock (SseConnection.java:189) takes the documented timeout path at once
 * (the 1000 ms of [SseConnectionTest] made the classic checker time out).
 */
class SseConnectionCloseTest : SseTestBase(0L) {
    @Operation fun connect(i: Int): Boolean = doConnect(i)
    @Operation fun send(i: Int): String = if (doSend(i) == "SUCCESS") "sent" else "not sent"
    @Operation fun clientClose(i: Int) = doClientClose(i)
    @Operation fun check(): String =
        "n=" + manager.connectionCount + " u=" + manager.getConnectionList(1L, 2, 3L).size +
            " A=" + health(0) + " msg=" + msgDelivered(0)

    private fun options() = settings(1000) {
        initial { actor(SseConnectionCloseTest::connect, 0) }
        parallel {
            thread { actor(SseConnectionCloseTest::send, 0) }
            thread { actor(SseConnectionCloseTest::clientClose, 0) }
        }
        post { actor(SseConnectionCloseTest::check) }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * FIRST VERSION, kept for its logs (WRONG-TEST, superseded by [SseConnectionCloseTest]): its sequential specification
 * expects the close event in every run, but SseConnection.closeWithLastEvent documents that a close that times out on
 * the send lock completes the emitter without it (SseConnection.java:153-157), which sc/jmm explored.
 * SseConnection: a business event is sent to registered connection A while the client closes A.
 * "close 事件与 complete 在发送锁内完成，之后不会再发送其他事件" (SseEmitterSessionManager.java:181):
 * sequentially either the event goes out before the close event (send = SUCCESS) or the send fails (FAILED);
 * no event ever follows the close event, and A leaves the index.
 */
class SseConnectionTest : SseTestBase() {
    @Operation fun register(i: Int): Boolean = doRegister(i)
    @Operation fun send(i: Int): String = doSend(i)
    @Operation fun clientClose(i: Int) = doClientClose(i)
    @Operation fun state(): String = doState()

    private fun options() = settings {
        initial { actor(SseConnectionTest::register, 0) }
        parallel {
            thread { actor(SseConnectionTest::send, 0) }
            thread { actor(SseConnectionTest::clientClose, 0) }
        }
        post { actor(SseConnectionTest::state) }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

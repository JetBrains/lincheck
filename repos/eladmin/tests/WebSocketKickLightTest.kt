// elunez/eladmin @ 248ebd3 — vip.eladmin.common.websocket.WebSocketServer against a forced logout, as in
// WebSocketKickTest, with a light fake in place of WebSocketTicketService + RedisUtils + TokenProvider: the full test
// is too slow for every checker (RESULT.md), because every execution also runs Spring Data's RedisTemplate
// constructors and six regular-expression matches. The fake keeps what the protocol relies on: the ticket is taken
// atomically (the TAKE_TICKET script), and the session is "active" while its key exists.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import vip.eladmin.common.api.WebSocketAuthApi
import vip.eladmin.common.utils.SpringBeanHolder
import vip.eladmin.common.websocket.WebSocketServer

/** What `WebSocketTicketService.issueTicket` stores for a ticket: "channel|sessionId|userId" (lines 48-49). */
class Ticket(val channel: String, val sessionId: String, val userId: Long)

/**
 * `WebSocketTicketService.consumeTicket` and `isSessionActive` (WebSocketTicketService.java:54-72) over the fake Redis,
 * keyed directly by ticket and session id (the real keys add constant prefixes and pass format checks).
 */
class FakeTicketService(private val redis: FakeRedis) : WebSocketAuthApi {
    override fun issueTicket(token: String?, channel: String?): String = throw UnsupportedOperationException()

    override fun consumeTicket(ticket: String?, channel: String?): WebSocketAuthApi.Connection? {
        val t = (if (ticket == null) null else redis.remove(ticket)) as Ticket? ?: return null   // GET + DEL, atomic
        if (t.channel != channel || !isSessionActive(t.sessionId)) return null
        return WebSocketAuthApi.Connection(t.sessionId, t.userId)
    }

    override fun isSessionActive(sessionId: String?): Boolean = sessionId != null && redis.has(sessionId)
}

class WebSocketKickLightTest {
    private val redis = FakeRedis()
    private val sessions = arrayOf(FakeWsSession(TICKET0), FakeWsSession(TICKET1))
    private val endpoints = arrayOf(WebSocketServer(), WebSocketServer())

    init {
        // Endpoints of the session left in the static set by an aborted earlier execution.
        WebSocketServer.closeSession(SESSION_ID)
        // WebSocketServer.authenticate looks the ticket service up through the static holder (line 133).
        SpringBeanHolder().setApplicationContext(OneBeanContext(FakeTicketService(redis)))
        redis.put(SESSION_ID, "online session")
        redis.put(TICKET0, Ticket(CHANNEL, SESSION_ID, USER_ID))
        redis.put(TICKET1, Ticket(CHANNEL, SESSION_ID, USER_ID))
    }

    /** The container opens connection [i] (`@OnOpen`); returns whether it is still open when `onOpen` returns. */
    @Operation fun open(i: Int): Boolean {
        endpoints[i].onOpen(sessions[i], CHANNEL)
        return sessions[i].isOpen
    }

    /** `OnlineUserService.kickOutSessions` for one session (lines 141-142): delete the session key, close its sockets. */
    @Operation fun kick() {
        redis.remove(SESSION_ID)
        WebSocketServer.closeSession(SESSION_ID)
    }

    /** How many of the two connections are still open; then the container's `@OnClose` empties the static set. */
    @Operation fun openConnections(): Int {
        var n = 0
        for (s in sessions) if (s.isOpen) n++
        for (e in endpoints) e.onClose()
        return n
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            // Sequentially, in any order, the kicked session has no open connection: openConnections() = 0.
            addCustomScenario {
                parallel {
                    thread { actor(WebSocketKickLightTest::open, 0) }
                    thread { actor(WebSocketKickLightTest::kick) }
                }
                post { actor(WebSocketKickLightTest::openConnections) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(WebSocketKickLightTest::open, 0); actor(WebSocketKickLightTest::open, 1) }
                    thread { actor(WebSocketKickLightTest::kick) }
                }
                post { actor(WebSocketKickLightTest::openConnections) }
            }
            // Without a kick both connections stay open: openConnections() = 2.
            addCustomScenario {
                parallel {
                    thread { actor(WebSocketKickLightTest::open, 0) }
                    thread { actor(WebSocketKickLightTest::open, 1) }
                }
                post { actor(WebSocketKickLightTest::openConnections) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val CHANNEL = "notice"
        const val USER_ID = 7L
        const val SESSION_ID =
            "8c6976e5b5410415bde908bd4dee15dfb167a9c873fc4bb8a81f6f2ab448a918:0123456789abcdef0123456789abcdef"
        const val TICKET0 = "11111111111111111111111111111111"
        const val TICKET1 = "22222222222222222222222222222222"

        init {
            // Class initialisation outside the analysed executions, and a sequential check that the fakes are wired.
            val t = WebSocketKickLightTest()
            check(t.open(0)) { "a connection with a valid ticket did not open" }
            t.kick()
            check(!t.sessions[0].isOpen) { "kick() did not close the open connection" }
            check(!t.open(1)) { "a connection of a kicked session opened" }
            check(t.openConnections() == 0)
        }
    }
}

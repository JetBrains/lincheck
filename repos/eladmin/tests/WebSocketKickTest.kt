// elunez/eladmin @ 248ebd3 — vip.eladmin.common.websocket.WebSocketServer, the registry of authenticated WebSocket
// connections (a static CopyOnWriteArraySet), against a forced logout of the connection's online session.
//
// The connection side (WebSocketServer.onOpen, lines 75-87): consume the one-time ticket (WebSocketTicketService,
// which also checks that the session is online), add the endpoint to the set, then check the session again.
// The kick side (OnlineUserService.kickOutSessions, lines 140-143, and logout, lines 121-122): delete the session key in
// Redis, then close every endpoint of the set bound to that session (WebSocketServer.closeSession, lines 173-179).
// "Write mine, then read yours" on both sides: whatever the interleaving, the connection must end up closed.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import vip.eladmin.common.utils.RedisUtils
import vip.eladmin.common.utils.SpringBeanHolder
import vip.eladmin.common.websocket.WebSocketServer
import vip.eladmin.system.auth.config.SecurityProperties
import vip.eladmin.system.auth.service.WebSocketTicketService
import vip.eladmin.system.auth.token.TokenProvider

class WebSocketKickTest {
    private val redis = FakeRedis()
    private val redisUtils = RedisUtils(FakeRedisTemplate(redis))
    private val tokenProvider = TokenProvider(SecurityProperties().apply { onlineKey = ONLINE_KEY }, redisUtils)
    private val ticketService =
        WebSocketTicketService(FakeStringRedisTemplate(redis), redisUtils, UnusedTokenAuthApi, tokenProvider)

    // Two browser tabs of the same login session, each with its own ticket (WebSocketTicketService.issueTicket stores
    // "channel|sessionId|userId" under "websocket::ticket:" + ticket, lines 47-49).
    private val sessions = arrayOf(FakeWsSession(TICKETS[0]), FakeWsSession(TICKETS[1]))
    private val endpoints = arrayOf(WebSocketServer(), WebSocketServer())

    init {
        // Endpoints of the session left in the static set by an aborted earlier execution.
        WebSocketServer.closeSession(SESSION_ID)
        // WebSocketServer.authenticate looks the ticket service up through the static holder (line 133).
        SpringBeanHolder().setApplicationContext(OneBeanContext(ticketService))
        redis.put(tokenProvider.sessionKey(SESSION_ID), "online session")
        redis.put(TICKET_PREFIX + TICKETS[0], "$CHANNEL|$SESSION_ID|$USER_ID")
        redis.put(TICKET_PREFIX + TICKETS[1], "$CHANNEL|$SESSION_ID|$USER_ID")
    }

    /** The container opens connection [i] (`@OnOpen`); returns whether it is still open when `onOpen` returns. */
    @Operation fun open(i: Int): Boolean {
        endpoints[i].onOpen(sessions[i], CHANNEL)
        return sessions[i].isOpen
    }

    /** An administrator kicks the session out: `OnlineUserService.kickOutSessions` for one session id. */
    @Operation fun kick() {
        redisUtils.del(tokenProvider.sessionKey(SESSION_ID))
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
        // Regular expressions on the 97-character session id run loops of up to 64 iterations.
        modelChecking { loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            minimizeFailedScenario = false
            // Sequentially, in any order, the kicked session has no open connection: openConnections() = 0.
            addCustomScenario {
                parallel {
                    thread { actor(WebSocketKickTest::open, 0) }
                    thread { actor(WebSocketKickTest::kick) }
                }
                post { actor(WebSocketKickTest::openConnections) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(WebSocketKickTest::open, 0); actor(WebSocketKickTest::open, 1) }
                    thread { actor(WebSocketKickTest::kick) }
                }
                post { actor(WebSocketKickTest::openConnections) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val ONLINE_KEY = "online_token:"          // jwt.online-key of application-dev.yml / -prod.yml
        const val CHANNEL = "notice"
        const val USER_ID = 7L
        const val TICKET_PREFIX = "websocket::ticket:"  // WebSocketTicketService.TICKET_PREFIX, line 26
        // TokenProvider.getSessionId: sha256(username) + ":" + jti (lines 163-174); here sha256("admin").
        const val SESSION_ID =
            "8c6976e5b5410415bde908bd4dee15dfb167a9c873fc4bb8a81f6f2ab448a918:0123456789abcdef0123456789abcdef"
        val TICKETS = arrayOf("11111111111111111111111111111111", "22222222222222222222222222222222")

        init {
            // Class initialisation (loggers, regex patterns, Spring Data templates, CloseReason) outside the analysed
            // executions, and a sequential check that the fakes are wired: without the check every scenario could pass
            // with connections that never open.
            val t = WebSocketKickTest()
            check(t.open(0)) { "a connection with a valid ticket did not open" }
            t.kick()
            check(!t.sessions[0].isOpen) { "kick() did not close the open connection" }
            check(!t.open(1)) { "a connection of a kicked session opened" }
            check(t.openConnections() == 0)
        }
    }
}

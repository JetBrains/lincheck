// YunaiV/ruoyi-vue-pro @ 8a50856 — cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionManagerImpl,
// the framework's registry of open WebSocket sessions (id -> session, and userType -> userId -> sessions), used by
// every WebSocket message sender to find a user's connections. A user opens a new connection while their last open
// one closes: removeSession drops the user's (now empty) list from the index while addSession appends the new session
// to that same list, so the new session is open and known by id but no message to the user ever reaches it.
import cn.iocoder.yudao.framework.security.core.LoginUser
import cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionManagerImpl
import cn.iocoder.yudao.framework.websocket.core.util.WebSocketFrameworkUtils
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketExtension
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import java.net.InetSocketAddress
import java.net.URI
import java.security.Principal

/**
 * A WebSocket session as the manager sees it: an id and the attributes map in which `LoginUserHandshakeInterceptor`
 * stored the login user (`WebSocketFrameworkUtils.setLoginUser`, WebSocketFrameworkUtils.java:29-31).
 * Nothing else is called by `WebSocketSessionManagerImpl`.
 */
class FakeWebSocketSession(private val id: String, user: LoginUser) : WebSocketSession {
    private val attributes: MutableMap<String, Any> = HashMap()

    init {
        WebSocketFrameworkUtils.setLoginUser(user, attributes)
    }

    override fun getId(): String = id
    override fun getAttributes(): MutableMap<String, Any> = attributes
    override fun getUri(): URI? = null
    override fun getHandshakeHeaders(): HttpHeaders = HttpHeaders()
    override fun getPrincipal(): Principal? = null
    override fun getLocalAddress(): InetSocketAddress? = null
    override fun getRemoteAddress(): InetSocketAddress? = null
    override fun getAcceptedProtocol(): String? = null
    override fun setTextMessageSizeLimit(messageSizeLimit: Int) {}
    override fun getTextMessageSizeLimit(): Int = 0
    override fun setBinaryMessageSizeLimit(messageSizeLimit: Int) {}
    override fun getBinaryMessageSizeLimit(): Int = 0
    override fun getExtensions(): MutableList<WebSocketExtension> = ArrayList()
    override fun sendMessage(message: WebSocketMessage<*>) {}
    override fun isOpen(): Boolean = true
    override fun close() {}
    override fun close(status: CloseStatus) {}
}

class FindingWebSocketSessionLostTest {
    private val manager = WebSocketSessionManagerImpl()

    // One admin user (UserTypeEnum.ADMIN = 2) with three connections, e.g. browser tabs or reconnects.
    private val user = LoginUser().apply { id = USER_ID; userType = USER_TYPE; tenantId = 1L }
    private val sessions = arrayOf(
        FakeWebSocketSession("s0", user), FakeWebSocketSession("s1", user), FakeWebSocketSession("s2", user))

    /** A connection is established: `WebSocketSessionHandlerDecorator.afterConnectionEstablished` (line 56). */
    @Operation fun add(i: Int) = manager.addSession(sessions[i])

    /** A connection is closed: `WebSocketSessionHandlerDecorator.afterConnectionClosed` (line 61). */
    @Operation fun remove(i: Int) = manager.removeSession(sessions[i])

    /**
     * What a sender finds: the user's sessions (`getSessionList(userType, userId)`, used by
     * `AbstractWebSocketMessageSender.getSessionList`, line 135) and the sessions known by id (`getSession`).
     */
    @Operation fun state(): String {
        val users = manager.getSessionList(USER_TYPE, USER_ID)
        val sb = StringBuilder("user=[")
        for (i in 0 until 3) if (users.contains(sessions[i])) sb.append(sessions[i].id)
        sb.append("] ids=[")
        for (i in 0 until 3) if (manager.getSession(sessions[i].id) != null) sb.append(sessions[i].id)
        return sb.append(']').toString()
    }

    // The user has connection s0; connection s1 opens while s0 closes. Sequentially, in either order, the user's
    // list ends up as [s1]: state() = "user=[s1] ids=[s1]".
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingWebSocketSessionLostTest::add, 0) }
                parallel {
                    thread { actor(FindingWebSocketSessionLostTest::add, 1) }
                    thread { actor(FindingWebSocketSessionLostTest::remove, 0) }
                }
                post { actor(FindingWebSocketSessionLostTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val USER_TYPE = 2
        const val USER_ID = 3L

        init {
            // Class initialisation of the manager, hutool's CollUtil and the JDK collections outside the analysed runs.
            val u = LoginUser().apply { id = 9L; userType = 1 }
            val m = WebSocketSessionManagerImpl()
            val s = FakeWebSocketSession("init", u)
            m.addSession(s)
            m.getSessionList(1, 9L)
            m.removeSession(s)
        }
    }
}

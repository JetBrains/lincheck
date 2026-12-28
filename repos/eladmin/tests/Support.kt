// elunez/eladmin @ 248ebd3 — fakes shared by the tests: an in-memory Redis behind the two Spring Data templates that
// eladmin's classes call, a WebSocket session, and an ApplicationContext for the static SpringBeanHolder.
import org.springframework.context.ApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import vip.eladmin.common.api.TokenAuthApi
import java.net.URI
import java.security.Principal
import javax.websocket.CloseReason
import javax.websocket.Extension
import javax.websocket.MessageHandler
import javax.websocket.RemoteEndpoint
import javax.websocket.Session
import javax.websocket.WebSocketContainer

/**
 * The Redis server: a key space in which every command is atomic, as Redis runs one command (or one Lua script) at a
 * time. Expiry plays no role in the tested scenarios.
 */
class FakeRedis {
    private val data = HashMap<String, Any>()

    @Synchronized fun put(key: String, value: Any) { data[key] = value }
    @Synchronized fun has(key: String): Boolean = data.containsKey(key)
    @Synchronized fun remove(key: String): Any? = data.remove(key)
}

/** The `RedisTemplate<Object, Object>` behind `RedisUtils`: only `hasKey` and `delete` are used by the tested paths. */
class FakeRedisTemplate(private val redis: FakeRedis) : RedisTemplate<Any, Any>() {
    override fun hasKey(key: Any): Boolean = redis.has(key as String)
    override fun delete(key: Any): Boolean = redis.remove(key as String) != null
}

/**
 * The `StringRedisTemplate` of `WebSocketTicketService`: its only call is `execute(TAKE_TICKET, [key])`, the Lua script
 * "GET the key, DEL it if present, return the value" (WebSocketTicketService.java:28-30), atomic in Redis.
 */
class FakeStringRedisTemplate(private val redis: FakeRedis) : StringRedisTemplate() {
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any?> execute(script: RedisScript<T>, keys: List<String>, vararg args: Any?): T =
        redis.remove(keys[0]) as T
}

/** `WebSocketTicketService` needs a `TokenAuthApi` only to issue tickets, which the tests do directly in the fake Redis. */
object UnusedTokenAuthApi : TokenAuthApi {
    override fun isValidToken(rawToken: String?): Boolean = throw UnsupportedOperationException()
    override fun resolveSessionId(rawToken: String?): String = throw UnsupportedOperationException()
}

/**
 * A client connection as `WebSocketServer` uses it: the handshake's query parameters (`ticket`), `isOpen` and
 * `close(CloseReason)`. The state is volatile, like Tomcat's `WsSession.state`.
 */
class FakeWsSession(ticket: String) : Session {
    private val params: Map<String, List<String>> =
        java.util.Collections.singletonMap("ticket", java.util.Collections.singletonList(ticket))
    @Volatile private var open = true

    override fun isOpen(): Boolean = open
    override fun close(closeReason: CloseReason?) { open = false }
    override fun close() { open = false }
    override fun getRequestParameterMap(): Map<String, List<String>> = params

    override fun getContainer(): WebSocketContainer = throw UnsupportedOperationException()
    override fun addMessageHandler(handler: MessageHandler?) { throw UnsupportedOperationException() }
    override fun <T : Any?> addMessageHandler(clazz: Class<T>?, handler: MessageHandler.Whole<T>?) {
        throw UnsupportedOperationException()
    }
    override fun <T : Any?> addMessageHandler(clazz: Class<T>?, handler: MessageHandler.Partial<T>?) {
        throw UnsupportedOperationException()
    }
    override fun getMessageHandlers(): MutableSet<MessageHandler> = throw UnsupportedOperationException()
    override fun removeMessageHandler(handler: MessageHandler?) { throw UnsupportedOperationException() }
    override fun getProtocolVersion(): String = throw UnsupportedOperationException()
    override fun getNegotiatedSubprotocol(): String = throw UnsupportedOperationException()
    override fun getNegotiatedExtensions(): MutableList<Extension> = throw UnsupportedOperationException()
    override fun isSecure(): Boolean = throw UnsupportedOperationException()
    override fun getMaxIdleTimeout(): Long = throw UnsupportedOperationException()
    override fun setMaxIdleTimeout(milliseconds: Long) { throw UnsupportedOperationException() }
    override fun setMaxBinaryMessageBufferSize(length: Int) { throw UnsupportedOperationException() }
    override fun getMaxBinaryMessageBufferSize(): Int = throw UnsupportedOperationException()
    override fun setMaxTextMessageBufferSize(length: Int) { throw UnsupportedOperationException() }
    override fun getMaxTextMessageBufferSize(): Int = throw UnsupportedOperationException()
    override fun getAsyncRemote(): RemoteEndpoint.Async = throw UnsupportedOperationException()
    override fun getBasicRemote(): RemoteEndpoint.Basic = throw UnsupportedOperationException()
    override fun getId(): String = throw UnsupportedOperationException()
    override fun getRequestURI(): URI = throw UnsupportedOperationException()
    override fun getQueryString(): String = throw UnsupportedOperationException()
    override fun getPathParameters(): MutableMap<String, String> = throw UnsupportedOperationException()
    override fun getUserProperties(): MutableMap<String, Any> = throw UnsupportedOperationException()
    override fun getUserPrincipal(): Principal = throw UnsupportedOperationException()
    override fun getOpenSessions(): MutableSet<Session> = throw UnsupportedOperationException()
}

/** Never refreshed and never called: the delegate for the members of `ApplicationContext` the fakes do not override. */
val UNUSED_CONTEXT: ApplicationContext = GenericApplicationContext()

/** The Spring context as `SpringBeanHolder.getBean(Class)` sees it: one bean, returned for any requested type. */
class OneBeanContext(private val bean: Any) : ApplicationContext by UNUSED_CONTEXT {
    override fun <T : Any?> getBean(requiredType: Class<T>): T = requiredType.cast(bean)
}

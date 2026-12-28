// Selenium 4.55.0 — fakes shared by the tests: the collaborators that the tested classes only call into
// (event bus, session factory, browser session). Each fake is the smallest implementation of the public interface.
import org.openqa.selenium.Capabilities
import org.openqa.selenium.ImmutableCapabilities
import org.openqa.selenium.WebDriverException
import org.openqa.selenium.events.Event
import org.openqa.selenium.events.EventBus
import org.openqa.selenium.events.EventListener
import org.openqa.selenium.grid.data.CreateSessionRequest
import org.openqa.selenium.grid.node.ActiveSession
import org.openqa.selenium.grid.node.SessionFactory
import org.openqa.selenium.internal.Either
import org.openqa.selenium.remote.Dialect
import org.openqa.selenium.remote.SessionId
import org.openqa.selenium.remote.http.HttpRequest
import org.openqa.selenium.remote.http.HttpResponse
import java.net.URI
import java.time.Instant
import java.util.logging.Level
import java.util.logging.Logger

/** The stereotype of every slot and session in the tests. */
val CHROME: Capabilities = ImmutableCapabilities("browserName", "chrome")

/** Where the fake node runs. */
val NODE_URI: URI = URI.create("http://node:5555")

/**
 * Turns java.util.logging off before anything runs under a checker: the tested classes log on every state change
 * (`LOG.info(...)`), and a console handler would write to stderr inside the explored code.
 */
fun silenceLogging() {
    Logger.getLogger("").level = Level.OFF
}

/** Event bus that drops every event; the tests look at the tested structure's own state. */
class DroppingEventBus : EventBus {
    override fun isReady(): Boolean = true
    override fun addListener(listener: EventListener<*>) {}
    override fun fire(event: Event) {}
    override fun close() {}
}

/**
 * A browser session that does nothing. `execute` returns this session's own response object,
 * so a test can tell which session a command reached by identity, without strings.
 */
class FakeSession(name: String) : ActiveSession {
    private val id = SessionId(name)
    val response = HttpResponse()

    override fun getId(): SessionId = id
    override fun getStereotype(): Capabilities = CHROME
    override fun getCapabilities(): Capabilities = CHROME
    override fun getStartTime(): Instant = Instant.EPOCH
    override fun getUri(): URI = NODE_URI
    override fun getUpstreamDialect(): Dialect = Dialect.W3C
    override fun getDownstreamDialect(): Dialect = Dialect.W3C
    override fun stop() {}
    override fun execute(req: HttpRequest): HttpResponse = response
}

/** A session factory that always succeeds: request metadata `"name" -> "s2"` gets [s2], anything else [s1]. */
class FakeFactory(private val s1: ActiveSession, private val s2: ActiveSession) : SessionFactory {
    override fun getStereotype(): Capabilities = CHROME
    override fun test(capabilities: Capabilities): Boolean = true
    override fun apply(request: CreateSessionRequest): Either<WebDriverException, ActiveSession> =
        Either.right(if ("s2" == request.metadata["name"]) s2 else s1)
}

/** A new-session request as the distributor sends it to the node. */
fun sessionRequest(name: String): CreateSessionRequest =
    CreateSessionRequest(java.util.Set.of(Dialect.W3C), CHROME, java.util.Map.of<String, Any>("name", name))

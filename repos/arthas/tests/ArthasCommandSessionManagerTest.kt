// arthas-mcp-server 4.3.6 — ArthasCommandSessionManager, the per-MCP-session map from the MCP session id to its
// Arthas command session. getCommandSession() is called for every request and notification of the MCP session
// (McpStreamableServerSession.createCommandContext, line 459); it looks the binding up in a ConcurrentHashMap and,
// when there is none, creates an Arthas session and puts the binding (get, create, put: no atomic step).
// The Arthas side is a fake (ArthasSupport.kt) that counts open sessions.
import com.taobao.arthas.mcp.server.session.ArthasCommandSessionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ArthasCommandSessionManagerTest {
    private val arthas = FakeCommandExecutor()
    private val manager = ArthasCommandSessionManager(arthas)

    /** A request of MCP session "m": the Arthas session it runs in. */
    @Operation fun request(): String = manager.getCommandSession("m", null).arthasSessionId

    /** McpStreamableServerSession.close()/closeGracefully() (lines 285, 301). */
    @Operation fun close() = manager.closeCommandSession("m")

    /** Arthas sessions opened by the manager and not closed. */
    @Operation fun openSessions(): Int = arthas.openSessions()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

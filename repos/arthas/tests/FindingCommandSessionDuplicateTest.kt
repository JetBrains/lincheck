// arthas-mcp-server 4.3.6 — ArthasCommandSessionManager: the first two requests of an MCP session, run at the same
// time, both find no binding and each create an Arthas session; the second put overwrites the first binding, so the
// two requests run in different Arthas sessions and the first one is never closed.
import com.taobao.arthas.mcp.server.session.ArthasCommandSessionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCommandSessionDuplicateTest {
    private val arthas = FakeCommandExecutor()
    private val manager = ArthasCommandSessionManager(arthas)

    @Operation fun request(): String = manager.getCommandSession("m", null).arthasSessionId
    @Operation fun close() = manager.closeCommandSession("m")
    @Operation fun openSessions(): Int = arthas.openSessions()

    // Two requests of a new MCP session, then the session is closed.
    // Sequentially both requests get "a1", and no Arthas session is open after close().
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingCommandSessionDuplicateTest::request) }
                    thread { actor(FindingCommandSessionDuplicateTest::request) }
                }
                post {
                    actor(FindingCommandSessionDuplicateTest::close)
                    actor(FindingCommandSessionDuplicateTest::openSessions)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

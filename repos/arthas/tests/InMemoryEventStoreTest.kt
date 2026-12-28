// arthas-mcp-server 4.3.6 — InMemoryEventStore, the per-MCP-session store of outbound events kept for stream
// resumability: a ConcurrentHashMap from session id to a plain ArrayList of events, and an AtomicLong event id.
// storeEvent() is called by every outbound notification and request of the session's streams
// (McpStreamableServerSession.java:369, 411), from whichever thread sends it.
import com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class InMemoryEventStoreTest {
    private val store = InMemoryEventStore()

    /** Stores one progress notification for session "s"; returns its event id. */
    @Operation fun store(): String = store.storeEvent("s", progressNotification())

    /** The ids the store keeps for session "s" (see storedEventIds). */
    @Operation fun events(): String = storedEventIds(store, "s")

    /** What McpStreamableServerSession.delete() calls (line 132). */
    @Operation fun removeSession() = store.removeSessionEvents("s")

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

// arthas-mcp-server 4.3.6 — InMemoryEventStore: two notifications stored concurrently for the same MCP session;
// both get an event id, but the session's plain ArrayList keeps only one of them, so the other can never be replayed.
import com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingEventStoreLostEventTest {
    private val store = InMemoryEventStore()

    @Operation fun store(): String = store.storeEvent("s", progressNotification())
    // Count and sorted ids: the first version of this test listed the ids in list order, and the classic checker
    // then reported an order inversion first ("1,3,2", out/logs/FindingEventStoreLostEventTest.v1-unsorted.*.log).
    @Operation fun events(): String = storedEventIdSet(store, "s")

    // The session already has one event (its list exists); two threads store one more each.
    // Sequentially the ids are "1", "2", "3" and the list holds all three: "3: [1, 2, 3]".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingEventStoreLostEventTest::store) }
                parallel {
                    thread { actor(FindingEventStoreLostEventTest::store) }
                    thread { actor(FindingEventStoreLostEventTest::store) }
                }
                post { actor(FindingEventStoreLostEventTest::events) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

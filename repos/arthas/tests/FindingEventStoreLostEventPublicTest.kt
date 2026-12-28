// arthas-mcp-server 4.3.6 — F1 (verifier): the lost event of FindingEventStoreLostEventTest, observed through the public
// API only. The scenario is the same (one event stored, then two stores in parallel); the post part asks the store's
// own replay method, getEventsForSession(sessionId, fromEventId), which of the ids "1", "2", "3" it can find,
// instead of reading the private list by reflection.
import com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * The ids among "1".."[n]" that `getEventsForSession(sessionId, id)` finds, e.g. "1,2,3".
 *
 * For a stored id the call either returns a stream that starts with that event, or throws
 * ConcurrentModificationException: it removes the found event from the list inside its own for-each
 * (InMemoryEventStore.java:99-111, verifier's F4). For an id that is not stored it walks the whole list without
 * changing it and returns an empty stream. Either way it removes at most the event it found, so the probes do not
 * disturb each other.
 */
fun replayableIds(store: InMemoryEventStore, sessionId: String, n: Int): String {
    val sb = StringBuilder()
    var i = 1
    while (i <= n) {
        val id = i.toString()
        val found = try {
            store.getEventsForSession(sessionId, id).iterator().hasNext()
        } catch (e: java.util.ConcurrentModificationException) {
            true
        }
        if (found) {
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(id)
        }
        i++
    }
    return sb.toString()
}

class FindingEventStoreLostEventPublicTest {
    private val store = InMemoryEventStore()

    @Operation fun store(): String = store.storeEvent("s", progressNotification())
    @Operation fun replayable(): String = replayableIds(store, "s", 3)

    // Sequentially the three stores return "1", "2", "3" and the replay method finds all three: "1,2,3".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingEventStoreLostEventPublicTest::store) }
                parallel {
                    thread { actor(FindingEventStoreLostEventPublicTest::store) }
                    thread { actor(FindingEventStoreLostEventPublicTest::store) }
                }
                post { actor(FindingEventStoreLostEventPublicTest::replayable) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// arthas-mcp-server 4.3.6 — F4 (verifier, from the agent's Notes): InMemoryEventStore.getEventsForSession, the replay
// method of the store, fails in one thread. When it finds the requested event it removes it from the session's
// ArrayList inside a for-each over that list (InMemoryEventStore.java:99-111). The iterator's next call then throws
// ConcurrentModificationException (ArrayList.Itr.next -> checkForComodification), unless the event was the
// second-to-last: then hasNext() is false at once and the last event is skipped.
// Plain JUnit (`sequential`, no Lincheck) and the same check under the classic model checker (`classic`).
import com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore
import org.jetbrains.lincheck.Lincheck
import org.junit.Test

/** A store whose session "s" holds the events "1", "2", "3" (stored in this order, one thread). */
private fun storeWithThreeEvents(): InMemoryEventStore {
    val store = InMemoryEventStore()
    store.storeEvent("s", progressNotification())
    store.storeEvent("s", progressNotification())
    store.storeEvent("s", progressNotification())
    return store
}

/** The ids of the replayed events ("2,3"), or "threw <exception class>". */
private fun replay(store: InMemoryEventStore, from: String?): String = try {
    val sb = StringBuilder()
    val it = store.getEventsForSession("s", from).iterator()
    while (it.hasNext()) {
        if (sb.isNotEmpty()) sb.append(',')
        sb.append(it.next().eventId)
    }
    sb.toString()
} catch (e: Exception) {
    "threw " + e.javaClass.simpleName
}

/**
 * Replays a store of three events from each stored id and returns the violations: a replay from a stored id must not
 * throw, and it must return every event stored after that id. Whether the event itself is included and what a
 * null id returns are printed but not checked (see VERIFY.md).
 */
private fun replayViolations(): List<String> {
    val violations = ArrayList<String>()
    val after = arrayOf("2,3", "3", "")
    for (k in 1..3) {
        val from = k.toString()
        val observed = replay(storeWithThreeEvents(), from)
        println("HUNT_OBS replay-from=$from events-after=[${after[k - 1]}] observed=[$observed]")
        val missing = after[k - 1].split(',').filter { it.isNotEmpty() && !observed.split(',').contains(it) }
        if (observed.startsWith("threw") || missing.isNotEmpty()) violations.add("from $from: $observed")
    }
    // What a failed replay leaves behind: the requested event is removed before the exception.
    val store = storeWithThreeEvents()
    val first = replay(store, "1")
    val second = replay(store, "1")
    println("HUNT_OBS replay-from=1 twice: first=[$first] second=[$second]")
    // Not checked: the null id ("replay from the beginning" in McpStreamableServerSession.replay's Javadoc).
    println("HUNT_OBS replay-from=null observed=[${replay(storeWithThreeEvents(), null)}]")
    // Control: an id that is not stored walks the list without removing anything.
    println("HUNT_OBS replay-from=9 observed=[${replay(storeWithThreeEvents(), "9")}]")
    return violations
}

class FindingEventStoreReplayTest {
    @Test fun sequential() {
        val v = replayViolations()
        check(v.isEmpty()) { "getEventsForSession violates its replay contract in one thread: $v" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(50) {
        val v = replayViolations()
        check(v.isEmpty()) { "getEventsForSession violates its replay contract in one thread: $v" }
    }
}

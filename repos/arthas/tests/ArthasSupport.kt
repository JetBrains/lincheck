// Test-side helpers for the arthas-mcp-server tests: a fake CommandExecutor and a read of InMemoryEventStore's
// per-session event lists. Nothing here replaces library code.
import com.taobao.arthas.mcp.server.CommandExecutor
import com.taobao.arthas.mcp.server.protocol.server.store.InMemoryEventStore
import com.taobao.arthas.mcp.server.protocol.spec.EventStore
import com.taobao.arthas.mcp.server.protocol.spec.McpSchema
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stands for arthas-core's CommandExecutorImpl: every createSession() opens a new Arthas session with the next id
 * ("a1", "a2", …), closeSession() closes it. openSessions() counts the sessions that were opened and not closed.
 */
class FakeCommandExecutor : CommandExecutor {
    private val ids = AtomicInteger()
    private val open = ConcurrentHashMap<String, Boolean>()

    fun openSessions(): Int = open.size

    override fun createSession(quiet: Boolean): Map<String, Any> {
        val id = "a" + ids.incrementAndGet()
        open[id] = true
        val result = HashMap<String, Any>()
        result["sessionId"] = id
        result["consumerId"] = "c" + id
        return result
    }

    override fun closeSession(sessionId: String?): Map<String, Any> {
        if (sessionId != null) open.remove(sessionId)
        return HashMap()
    }

    override fun setSessionAuth(sessionId: String?, authSubject: Any?) {}
    override fun setSessionUserId(sessionId: String?, userId: String?) {}

    override fun executeSync(commandLine: String?, timeout: Long, sessionId: String?, authSubject: Any?, userId: String?): Map<String, Any> =
        throw UnsupportedOperationException()
    override fun executeAsync(commandLine: String?, sessionId: String?): Map<String, Any> = throw UnsupportedOperationException()
    override fun pullResults(sessionId: String?, consumerId: String?): Map<String, Any> = throw UnsupportedOperationException()
    override fun interruptJob(sessionId: String?): Map<String, Any> = throw UnsupportedOperationException()
}

/** What McpStreamableServerSession stores for every outbound progress notification (McpStreamableServerSession.java:411). */
fun progressNotification(): McpSchema.JSONRPCMessage =
    McpSchema.JSONRPCNotification("2.0", "notifications/progress", null)

private val SESSION_EVENTS = InMemoryEventStore::class.java.getDeclaredField("sessionEvents").apply { isAccessible = true }

/**
 * The ids of the events the store keeps for [sessionId], in list order ("1,2,3"), or "none" without a list.
 * This is the list getEventsForSession() replays from; it is read by index (no iterator), so a read that overlaps
 * an add cannot throw ConcurrentModificationException.
 */
fun storedEventIds(store: InMemoryEventStore, sessionId: String): String {
    @Suppress("UNCHECKED_CAST")
    val sessions = SESSION_EVENTS.get(store) as Map<String, List<EventStore.StoredEvent?>>
    val events = sessions[sessionId] ?: return "none"
    val sb = StringBuilder()
    val n = events.size
    var i = 0
    while (i < n) {
        if (i > 0) sb.append(',')
        sb.append(events[i]?.eventId ?: "null")
        i++
    }
    return sb.toString()
}

/**
 * The same list as a count and the sorted ids ("3: [1, 2, 3]"): insensitive to the order of the ids in the list,
 * so that only a missing (or extra) event makes a difference.
 */
fun storedEventIdSet(store: InMemoryEventStore, sessionId: String): String {
    @Suppress("UNCHECKED_CAST")
    val sessions = SESSION_EVENTS.get(store) as Map<String, List<EventStore.StoredEvent?>>
    val events = sessions[sessionId] ?: return "none"
    val ids = java.util.TreeSet<String>()
    val n = events.size
    var i = 0
    while (i < n) {
        ids.add(events[i]?.eventId ?: "null")
        i++
    }
    return "$n: $ids"
}

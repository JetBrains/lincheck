// alibaba/canal 1.1.8 — helpers shared by the tests: binlog events with known positions, a CanalInstance fake
// that hands the embedded server a real MemoryMetaManager and a real MemoryEventStoreWithBuffer.
import com.alibaba.otter.canal.common.alarm.CanalAlarmHandler
import com.alibaba.otter.canal.instance.core.CanalInstance
import com.alibaba.otter.canal.instance.core.CanalMQConfig
import com.alibaba.otter.canal.meta.CanalMetaManager
import com.alibaba.otter.canal.parse.CanalEventParser
import com.alibaba.otter.canal.protocol.CanalEntry
import com.alibaba.otter.canal.protocol.ClientIdentity
import com.alibaba.otter.canal.protocol.Message
import com.alibaba.otter.canal.protocol.position.EntryPosition
import com.alibaba.otter.canal.protocol.position.LogPosition
import com.alibaba.otter.canal.sink.CanalEventSink
import com.alibaba.otter.canal.store.CanalEventStore
import com.alibaba.otter.canal.store.model.Event
import com.google.protobuf.ByteString
import java.util.concurrent.CountDownLatch

const val JOURNAL = "mysql-bin.000001"
const val DESTINATION = "example"

/**
 * Binlog event number [id]: offset 100 + id, timestamp 1000 + id, raw length 1, payload "e<id>".
 * A transaction end, so every event is a point the store may report as acknowledgeable.
 */
fun binlogEvent(id: Int): Event {
    val e = Event()
    e.journalName = JOURNAL
    e.position = 100L + id
    e.executeTime = 1000L + id
    e.serverId = 1L
    e.entryType = CanalEntry.EntryType.TRANSACTIONEND
    e.rawEntry = ByteString.copyFromUtf8("e$id")
    e.rawLength = 1L
    return e
}

/**
 * The position of [binlogEvent] number [id] (what `CanalEventUtils.checkPosition` compares), as a client passes it.
 * Its toString() avoids LogPosition's reflective one: the store puts the position into the message of the
 * exception for an unknown position (MemoryEventStoreWithBuffer.java:477), and the reflective toString hashes the
 * EntryPosition, whose hashCode() calls super.hashCode() — which overflows the stack under every Lincheck checker
 * (glide's tool gap G1, see RESULT.md).
 */
class ClientPosition(private val id: Int) : LogPosition() {
    init { postion = EntryPosition(JOURNAL, 100L + id, 1000L + id) }
    override fun toString(): String = "position($id)"
}

fun positionOf(id: Int): LogPosition = ClientPosition(id)

/** The event number a position points at, with `+` when the position is "included". */
fun describe(p: LogPosition?): String {
    if (p == null) return "null"
    val entry = p.postion
    return "" + (entry.position - 100L) + (if (entry.isIncluded) "+" else "")
}

/** A message as `batchId:[payloads]`; the server sends raw entries, which carry the "e<id>" payloads. */
fun describe(m: Message): String {
    val sb = StringBuilder().append(m.id).append(":[")
    val raw = m.rawEntries
    for (i in 0 until raw.size) {
        if (i > 0) sb.append(',')
        sb.append(raw[i].toStringUtf8())
    }
    return sb.append(']').toString()
}

/** Runs [action] and returns "ok", or the simple name of the exception it threw. */
inline fun attempt(action: () -> Unit): String =
    try {
        action()
        "ok"
    } catch (e: RuntimeException) {
        e.javaClass.simpleName
    }

/**
 * The parts of a canal instance the embedded server touches on the get/ack/rollback path.
 * [pauseBeforeStore] lets a schedule test stop one chosen thread the next time it asks for the store.
 */
class FakeCanalInstance(private val store: CanalEventStore<*>, private val meta: CanalMetaManager) : CanalInstance {
    @Volatile private var running = false
    @Volatile private var pausedThread: Thread? = null
    @Volatile private var reached: CountDownLatch? = null
    @Volatile private var resume: CountDownLatch? = null

    /** The next getEventStore() call of [thread] counts [reached] down and then waits for [resume]. */
    fun pauseBeforeStore(thread: Thread, reached: CountDownLatch, resume: CountDownLatch) {
        this.reached = reached
        this.resume = resume
        pausedThread = thread
    }

    override fun getDestination(): String = DESTINATION
    override fun getEventParser(): CanalEventParser<*>? = null
    override fun getEventSink(): CanalEventSink<*>? = null
    override fun getEventStore(): CanalEventStore<*> {
        if (Thread.currentThread() === pausedThread) {
            pausedThread = null
            reached!!.countDown()
            resume!!.await()
        }
        return store
    }
    override fun getMetaManager(): CanalMetaManager = meta
    override fun getAlarmHandler(): CanalAlarmHandler? = null
    override fun subscribeChange(identity: ClientIdentity?): Boolean = true
    override fun getMqConfig(): CanalMQConfig? = null
    override fun start() { running = true }
    override fun stop() { running = false }
    override fun isStart(): Boolean = running
}

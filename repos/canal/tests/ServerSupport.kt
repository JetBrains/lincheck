// alibaba/canal 1.1.8 — an embedded canal server (CanalServerWithEmbedded) over one destination whose instance
// holds a real MemoryMetaManager and a real MemoryEventStoreWithBuffer, as the default memory configuration does.
import com.alibaba.otter.canal.instance.core.CanalInstanceGenerator
import com.alibaba.otter.canal.meta.MemoryMetaManager
import com.alibaba.otter.canal.protocol.ClientIdentity
import com.alibaba.otter.canal.server.embedded.CanalServerWithEmbedded
import com.alibaba.otter.canal.store.memory.MemoryEventStoreWithBuffer

/**
 * A subscribed client and a store that holds binlog events 0..3 (four transactions).
 * The client's operations are the streaming API of the canal wiki: `getWithoutAck` hands out batches of two events
 * ("marks"), `ack(batchId)` confirms the oldest batch, `rollback(batchId)` gives a batch back.
 * Tests create it inside the first operation of a scenario, not in their constructor and not before the run: with
 * the canal classes loaded before the run, every checker reported "The execution has hung" (see RESULT.md).
 */
class EmbeddedServer {
    val client = ClientIdentity(DESTINATION, 1001.toShort())
    val store = MemoryEventStoreWithBuffer()
    val meta = MemoryMetaManager()
    val server = CanalServerWithEmbedded()
    val instance: FakeCanalInstance

    init {
        store.bufferSize = 16
        store.start()
        instance = FakeCanalInstance(store, meta)
        server.setCanalInstanceGenerator(CanalInstanceGenerator { instance })
        server.start()
        server.start(DESTINATION)
        server.subscribe(client)
        store.tryPut(java.util.Arrays.asList(binlogEvent(0), binlogEvent(1), binlogEvent(2), binlogEvent(3)))
    }

    /** The next batch of up to two events, as `batchId:[e<i>,...]` (`-1:[]` when nothing is left). */
    fun getWithoutAck(): String = describe(server.getWithoutAck(client, 2))

    fun ack(batchId: Int): String = attempt { server.ack(client, batchId.toLong()) }

    fun rollback(batchId: Int): String = attempt { server.rollback(client, batchId.toLong()) }
}

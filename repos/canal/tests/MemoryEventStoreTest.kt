// alibaba/canal 1.1.8 — MemoryEventStoreWithBuffer, the ring buffer between canal's parser/sink (put) and its
// clients (get/ack/rollback), checked for linearizability in the default memory-size batch mode.
//
// Every public operation runs under one ReentrantLock (MemoryEventStoreWithBuffer.java:104, 159, 214, 261, 362,
// 391, 427, 485); the three sequences are AtomicLongs and the slots a plain Event[] array.
import com.alibaba.otter.canal.store.memory.MemoryEventStoreWithBuffer
import com.alibaba.otter.canal.store.model.BatchMode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "id", gen = IntGen::class, conf = "2:4")
class MemoryEventStoreTest {
    // Four slots and a memory budget of four events (raw length 1, unit 1): MEMSIZE is canal.properties' default.
    private val store = MemoryEventStoreWithBuffer(BatchMode.MEMSIZE).apply {
        bufferSize = 4
        setBufferMemUnit(1)
        start()
    }

    /** The parser's non-blocking put of binlog event [id]: false when the buffer is full. */
    @Operation fun put(@Param(name = "id") id: Int): Boolean = store.tryPut(binlogEvent(id))

    /** A client's non-blocking get of one memory unit (one or two events): the event numbers handed out. */
    @Operation fun get(): String {
        val events = store.tryGet(null, 1).events
        val sb = StringBuilder("[")
        for (i in 0 until events.size) {
            if (i > 0) sb.append(',')
            sb.append(events[i].position - 100L)
        }
        return sb.append(']').toString()
    }

    /** Acknowledges up to binlog event [id]; a position that was not handed out throws CanalStoreException. */
    @Operation fun ack(@Param(name = "id") id: Int): String = attempt { store.ack(positionOf(id)) }

    @Operation fun rollback() = store.rollback()

    @Operation fun first(): String = describe(store.firstPosition)

    @Operation fun latest(): String = describe(store.latestPosition)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 800
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val t = MemoryEventStoreTest()
            check(t.put(2) && t.put(3))
            check(t.get() == "[2,3]")
            check(t.ack(3) == "ok")
            check(t.ack(9) == "CanalStoreException")
            t.rollback()
            t.first(); t.latest()
        }
    }
}

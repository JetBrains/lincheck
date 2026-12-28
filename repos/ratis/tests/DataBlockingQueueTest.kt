// Apache Ratis 3.3.1 — DataBlockingQueue ("This class is threadsafe."): a DataQueue (LinkedList + plain numBytes)
// whose operations take one ReentrantLock and signal its conditions. Element limit 2, byte limit 4, and an element's
// size in bytes is its value (1..3), so both limits can reject an offer. Only the non-blocking methods are tested.
import org.apache.ratis.util.DataBlockingQueue
import org.apache.ratis.util.SizeInBytes
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.ToLongFunction

class IntBytes : ToLongFunction<Int> {
    override fun applyAsLong(x: Int): Long = x.toLong()
}

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class DataBlockingQueueTest {
    private val q = DataBlockingQueue<Int>("q", SizeInBytes.valueOf(4), 2, IntBytes())

    @Operation fun offer(@Param(name = "x") x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()
    @Operation fun remove(@Param(name = "x") x: Int): Boolean = q.remove(x)
    @Operation fun numElements(): Int = q.numElements
    @Operation fun numBytes(): Long = q.numBytes

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The byte limit: 3 bytes queued; offer(1) fits only after the poll, offer(2) never while 3 is queued.
            addCustomScenario {
                initial { actor(DataBlockingQueueTest::offer, 3) }
                parallel {
                    thread { actor(DataBlockingQueueTest::offer, 1); actor(DataBlockingQueueTest::offer, 2) }
                    thread { actor(DataBlockingQueueTest::poll); actor(DataBlockingQueueTest::numBytes) }
                }
                post { actor(DataBlockingQueueTest::numElements) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = DataBlockingQueue<Int>("warm", SizeInBytes.valueOf(4), 2, IntBytes())
            check(warm.offer(3) && !warm.offer(2) && warm.offer(1) && !warm.offer(1))
            check(warm.peek() == 3 && warm.remove(1) && warm.numBytes == 3L && warm.numElements == 1)
            check(warm.poll() == 3 && warm.poll() == null)
        }
    }
}

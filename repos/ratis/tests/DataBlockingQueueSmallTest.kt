// Apache Ratis 3.3.1 — DataBlockingQueue, reduced: DataBlockingQueueTest timed out under sc and jmm in its first
// scenario (six locked operations; lock-heavy code is slow under the event-structure checker, defect L26).
// Two custom scenarios with one offer racing one poll: the byte limit (3 + 2 > 4 bytes) and the element limit (2).
import org.apache.ratis.util.DataBlockingQueue
import org.apache.ratis.util.SizeInBytes
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class DataBlockingQueueSmallTest {
    private val q = DataBlockingQueue<Int>("q", SizeInBytes.valueOf(4), 2, IntBytes())

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun numElements(): Int = q.numElements
    @Operation fun numBytes(): Long = q.numBytes

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            // offer(2) fits only after the poll has taken the 3 bytes.
            addCustomScenario {
                initial { actor(DataBlockingQueueSmallTest::offer, 3) }
                parallel {
                    thread { actor(DataBlockingQueueSmallTest::offer, 2) }
                    thread { actor(DataBlockingQueueSmallTest::poll) }
                }
                post { actor(DataBlockingQueueSmallTest::numBytes) }
            }
            // Two elements queued: the third fits only after the poll.
            addCustomScenario {
                initial { actor(DataBlockingQueueSmallTest::offer, 1); actor(DataBlockingQueueSmallTest::offer, 2) }
                parallel {
                    thread { actor(DataBlockingQueueSmallTest::offer, 1) }
                    thread { actor(DataBlockingQueueSmallTest::poll) }
                }
                post { actor(DataBlockingQueueSmallTest::numElements) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = DataBlockingQueue<Int>("warm", SizeInBytes.valueOf(4), 2, IntBytes())
            check(warm.offer(3) && !warm.offer(2) && warm.poll() == 3 && warm.numBytes == 0L && warm.numElements == 0)
        }
    }
}

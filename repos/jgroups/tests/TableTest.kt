// JGroups 5.5.8.Final — org.jgroups.util.Table, the retransmission/delivery store of NAKACK2 and UNICAST3
// (the default udp.xml/tcp.xml stacks), checked for linearizability under SC and under the relaxed JMM.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.jgroups.util.Table
import org.jgroups.util.Util
import org.junit.Test

/**
 * Table is shared by the threads that add received messages, the thread that removes and delivers them and the
 * retransmission/stability tasks; every public mutator takes the table's lock.
 * A small matrix (2 rows of 2 elements, offset 0) so that seqnos 1..5 cover row creation, resize and purge;
 * max_compaction_time = 0 disables the time-based compaction in purge() (no System.nanoTime()).
 * The unlocked statistics getters (size(), isEmpty(), "an appromximation of the number of elements") are left out.
 */
@Param(name = "seq", gen = IntGen::class, conf = "1:5")
class TableTest {
    private val t = Table<Int>(2, 2, 0L, 1.5, 0L)

    @Operation fun add(@Param(name = "seq") s: Int): Boolean = t.add(s.toLong(), s)
    @Operation fun get(@Param(name = "seq") s: Int): Int? = t.get(s.toLong())
    @Operation fun remove(): Int? = t.remove(true)
    @Operation fun removeMany(): List<Int>? = t.removeMany(true, 0)?.toList()
    @Operation fun purge(@Param(name = "seq") s: Int) = t.purge(s.toLong())
    @Operation fun highestDeliverable(): Long = t.getHighestDeliverable()
    @Operation fun digest(): String = t.getDigest().joinToString(",")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    // Util's static initializer (resource bundle, IP stack detection) runs here, outside the analysed scenario.
    private fun warmUp() { Util.getNextHigherPowerOfTwo(2) }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

/**
 * The same operations with smaller random scenarios (2 × 2 operations, 3 scenarios × 300 executions):
 * TableTest timed out under `sc` and `jmm` (every operation takes the ReentrantLock).
 */
@Param(name = "seq", gen = IntGen::class, conf = "1:5")
class TableSmallTest {
    private val t = Table<Int>(2, 2, 0L, 1.5, 0L)

    @Operation fun add(@Param(name = "seq") s: Int): Boolean = t.add(s.toLong(), s)
    @Operation fun get(@Param(name = "seq") s: Int): Int? = t.get(s.toLong())
    @Operation fun remove(): Int? = t.remove(true)
    @Operation fun removeMany(): List<Int>? = t.removeMany(true, 0)?.toList()
    @Operation fun purge(@Param(name = "seq") s: Int) = t.purge(s.toLong())
    @Operation fun highestDeliverable(): Long = t.getHighestDeliverable()
    @Operation fun digest(): String = t.getDigest().joinToString(",")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    private fun warmUp() { Util.getNextHigherPowerOfTwo(2) }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

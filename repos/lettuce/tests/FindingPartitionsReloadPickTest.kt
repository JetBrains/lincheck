// Lettuce 7.9.0 — what RedisAdvancedClusterAsyncCommandsImpl.randomkey() does with Partitions: size() from the read
// view, then getPartition(size - 1) from the internal list that reload() clears and refills under a lock the reader
// does not take. Racing a reload that shrinks the topology from two nodes to one, the pick throws
// IndexOutOfBoundsException. Two calls, so not a Partitions contract by itself; FindingPartitionsReloadTornReadTest
// shows the single-call violation.
import io.lettuce.core.cluster.models.partitions.Partitions
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPartitionsReloadPickTest {
    private val partitions = Partitions().apply { reload(listOf(clusterNode("n4"), clusterNode("n5"))) }

    @Operation fun reloadOne() = partitions.reload(listOf(clusterNode("n3")))
    @Operation fun pickLast(): String = pickLastNode(partitions)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPartitionsReloadPickTest::reloadOne) }
                    thread { actor(FindingPartitionsReloadPickTest::pickLast) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

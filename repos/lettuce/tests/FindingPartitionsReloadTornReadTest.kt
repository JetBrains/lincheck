// Lettuce 7.9.0 — Partitions.getPartition(int) reads the source ArrayList, not the read view, without the lock that
// reload() holds while it clears and refills that list. A reader of index 0 during a reload from two nodes to one
// sees the half-done update: IndexOutOfBoundsException (list empty) or null (slot already cleared), although every
// state the topology ever had has a node at index 0.
import io.lettuce.core.cluster.models.partitions.Partitions
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPartitionsReloadTornReadTest {
    private val partitions = Partitions().apply { reload(listOf(clusterNode("n4"), clusterNode("n5"))) }

    @Operation fun reloadOne() = partitions.reload(listOf(clusterNode("n3")))
    @Operation fun firstNode(): String = outcome { partitions.getPartition(0)?.nodeId ?: "null" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPartitionsReloadTornReadTest::reloadOne) }
                    thread { actor(FindingPartitionsReloadTornReadTest::firstNode) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

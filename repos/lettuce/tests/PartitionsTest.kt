// Lettuce 7.9.0 — Partitions, the cluster topology view shared by all cluster connections and reloaded in place by
// the topology refresh: reload() against the read operations. Random scenarios.
import io.lettuce.core.cluster.models.partitions.Partitions
import io.lettuce.core.cluster.models.partitions.RedisClusterNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

fun clusterNode(id: String): RedisClusterNode = RedisClusterNode().apply { nodeId = id }

/**
 * What `RedisAdvancedClusterAsyncCommandsImpl.randomkey()` does, with the last index instead of a random one.
 * Two calls, so not an operation of the random test (Partitions does not promise that they are atomic together);
 * used by FindingPartitionsReloadPickTest only.
 */
fun pickLastNode(partitions: Partitions): String = outcome {
    val n = partitions.size
    if (n == 0) "empty" else partitions.getPartition(n - 1)?.nodeId ?: "null"
}

class PartitionsTest {
    private val partitions = Partitions().apply { reload(listOf(clusterNode("n2"))) }

    @Operation fun reloadOne() = partitions.reload(listOf(clusterNode("n3")))
    @Operation fun reloadTwo() = partitions.reload(listOf(clusterNode("n4"), clusterNode("n5")))
    @Operation fun firstNode(): String = outcome { partitions.getPartition(0)?.nodeId ?: "null" }
    @Operation fun size(): Int = partitions.size
    @Operation fun nodeIds(): String = partitions.joinToString(",") { it.nodeId }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

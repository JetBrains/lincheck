// Guava 33.8.0-jre — com.google.common.graph.ImmutableNetwork, read concurrently by several threads.
//
// Contract (Network Javadoc): "Instances of ImmutableNetwork do not implement MutableNetwork (obviously!)
// and are contractually guaranteed to be unmodifiable and thread-safe."
//
// A network that allows parallel edges keeps, per node, a lazily built HashMultiset of its neighbours behind
// a plain `Reference` field (UndirectedMultiNetworkConnections.adjacentNodesReference,
// DirectedMultiNetworkConnections.predecessorsReference / successorsReference).
// A network without parallel edges answers the same queries from ImmutableBiMap views (the control case).
import com.google.common.graph.ImmutableNetwork
import com.google.common.graph.NetworkBuilder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Nodes 1, 2, 3; edges 1-2 ("a", and "b" when parallel edges are allowed) and 2-3 ("c"). */
fun sampleNetwork(directed: Boolean, parallelEdges: Boolean): ImmutableNetwork<Int, String> {
    val builder = (if (directed) NetworkBuilder.directed() else NetworkBuilder.undirected())
        .allowsParallelEdges(parallelEdges)
        .immutable<Int, String>()
    builder.addEdge(1, 2, "a")
    if (parallelEdges) builder.addEdge(1, 2, "b")
    builder.addEdge(2, 3, "c")
    return builder.build()
}

abstract class ImmutableNetworkTestBase(private val network: ImmutableNetwork<Int, String>) {
    protected fun doAdjacentNodes(node: Int): List<Int> = network.adjacentNodes(node).toList()
    protected fun doSuccessors(node: Int): List<Int> = network.successors(node).toList()
    protected fun doPredecessors(node: Int): List<Int> = network.predecessors(node).toList()
    protected fun doHasEdgeConnecting(): Boolean = network.hasEdgeConnecting(1, 2)
    protected fun doEdgesConnecting(): Int = network.edgesConnecting(1, 2).size

    // No operations before the parallel part: the lazily built per-node caches must be created inside it.
    protected fun baseOptions() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 2000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    protected abstract fun options(): LincheckSettings

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

@Param(name = "node", gen = IntGen::class, conf = "1:3")
class ImmutableMultiNetworkTest : ImmutableNetworkTestBase(sampleNetwork(directed = false, parallelEdges = true)) {
    @Operation fun adjacentNodes(@Param(name = "node") node: Int): List<Int> = doAdjacentNodes(node)
    @Operation fun hasEdgeConnecting(): Boolean = doHasEdgeConnecting()
    @Operation fun edgesConnecting(): Int = doEdgesConnecting()

    override fun options() = baseOptions()
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(ImmutableMultiNetworkTest::adjacentNodes, 1) }
                        thread { actor(ImmutableMultiNetworkTest::adjacentNodes, 1) }
                    }
                }
            }
        }
}

@Param(name = "node", gen = IntGen::class, conf = "1:3")
class ImmutableDirectedMultiNetworkTest : ImmutableNetworkTestBase(sampleNetwork(directed = true, parallelEdges = true)) {
    @Operation fun successors(@Param(name = "node") node: Int): List<Int> = doSuccessors(node)
    @Operation fun predecessors(@Param(name = "node") node: Int): List<Int> = doPredecessors(node)
    @Operation fun hasEdgeConnecting(): Boolean = doHasEdgeConnecting()
    @Operation fun edgesConnecting(): Int = doEdgesConnecting()

    override fun options() = baseOptions()
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(ImmutableDirectedMultiNetworkTest::successors, 1) }
                        thread { actor(ImmutableDirectedMultiNetworkTest::successors, 1) }
                    }
                }
            }
        }
}

// Control: the same queries on a network without parallel edges.
@Param(name = "node", gen = IntGen::class, conf = "1:3")
class ImmutableSimpleNetworkTest : ImmutableNetworkTestBase(sampleNetwork(directed = false, parallelEdges = false)) {
    @Operation fun adjacentNodes(@Param(name = "node") node: Int): List<Int> = doAdjacentNodes(node)
    @Operation fun hasEdgeConnecting(): Boolean = doHasEdgeConnecting()
    @Operation fun edgesConnecting(): Int = doEdgesConnecting()

    override fun options() = baseOptions()
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(ImmutableSimpleNetworkTest::adjacentNodes, 1) }
                        thread { actor(ImmutableSimpleNetworkTest::adjacentNodes, 1) }
                    }
                }
            }
        }
}

// Guava 33.8.0-jre — ImmutableNetwork with parallel edges: two threads ask the same immutable network
// whether nodes 1 and 2 are connected (they are, by the edges "a" and "b").
//
// Network Javadoc: "Instances of ImmutableNetwork do not implement MutableNetwork (obviously!) and are
// contractually guaranteed to be unmodifiable and thread-safe."
//
// The first query of a node builds a HashMultiset of its neighbours and stores it, wrapped in a SoftReference,
// into the plain field UndirectedMultiNetworkConnections.adjacentNodesReference. A second thread that reads
// the field through this data race may use the multiset without seeing the writes that filled it.
import com.google.common.graph.ImmutableNetwork
import com.google.common.graph.NetworkBuilder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingImmutableNetworkUnsafeCacheTest {
    private val network: ImmutableNetwork<Int, String> = NetworkBuilder.undirected()
        .allowsParallelEdges(true)
        .immutable<Int, String>()
        .addEdge(1, 2, "a")
        .addEdge(1, 2, "b")
        .build()

    @Operation fun hasEdgeConnecting(): Boolean = network.hasEdgeConnecting(1, 2)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingImmutableNetworkUnsafeCacheTest::hasEdgeConnecting) }
                    thread { actor(FindingImmutableNetworkUnsafeCacheTest::hasEdgeConnecting) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * The outcome set of the same program: both threads must answer `true`.
 * `sc` checks that this is the only outcome under sequential consistency;
 * `jmm` prints the outcomes of the relaxed model and fails when there are others.
 */
class ImmutableNetworkOutcomesLitmusTest {
    private fun run(model: Model): Exploration<String> = explore(model) {
        val network: ImmutableNetwork<Int, String> = NetworkBuilder.undirected()
            .allowsParallelEdges(true)
            .immutable<Int, String>()
            .addEdge(1, 2, "a")
            .addEdge(1, 2, "b")
            .build()
        var r1 = "none"
        var r2 = "none"
        val t1 = kotlin.concurrent.thread { r1 = try { network.hasEdgeConnecting(1, 2).toString() } catch (e: RuntimeException) { e.javaClass.simpleName } }
        val t2 = kotlin.concurrent.thread { r2 = try { network.hasEdgeConnecting(1, 2).toString() } catch (e: RuntimeException) { e.javaClass.simpleName } }
        t1.join(); t2.join()
        "$r1 $r2"
    }

    private fun verify(model: Model) {
        val e = run(model)
        println(e)
        println(e.stats)
        if (!e.exhausted) println("NOTE: not explored exhaustively under $model")
        check(e.failure == null) { "the model checker reported a failure" }
        check(e.exceptions.isEmpty()) { "exceptions: ${e.exceptions}" }
        check(e.distinctValues == setOf("true true")) { "outcomes other than (true, true): ${e.distinctValues}" }
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}

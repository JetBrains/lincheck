// concurrent-trees 2.6.1 — ConcurrentRadixTree: does a prefix scan, iterated to the end at once, see one version
// of the tree when two puts of one writer land in different branches during the scan?
import com.googlecode.concurrenttrees.radix.ConcurrentRadixTree
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Tree {a=1, b=1, bc=1}: root -> [a, b -> [c]]. The writer replaces the node "a" in the root's slot, then the node
 * "c" in the slot of "b". The scan reads the root's slots when it starts and the slots of "b" later.
 */
class RadixTreePrefixScanTest {
    private val tree = ConcurrentRadixTree<Int>(DefaultCharArrayNodeFactory()).apply {
        put("a", 1); put("b", 1); put("bc", 1)
    }

    @Operation fun putA2(): Int? = tree.put("a", 2)
    @Operation fun putBc2(): Int? = tree.put("bc", 2)
    @Operation fun scan(): List<String> =
        tree.getKeyValuePairsForKeysStartingWith("").map { "${it.key}=${it.value}" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(RadixTreePrefixScanTest::scan) }
                    thread { actor(RadixTreePrefixScanTest::putA2); actor(RadixTreePrefixScanTest::putBc2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

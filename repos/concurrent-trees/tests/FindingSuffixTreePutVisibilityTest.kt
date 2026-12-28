// concurrent-trees 2.6.1 — ConcurrentSuffixTree.put stores the value in its map before it adds the key's suffixes
// to the radix tree: a reader can find the key by exact lookup and then not find it among the keys ending with itself.
// The same behaviour was reported upstream as issue #33 (2020).
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import com.googlecode.concurrenttrees.suffix.ConcurrentSuffixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSuffixTreePutVisibilityTest {
    private val tree = ConcurrentSuffixTree<Int>(DefaultCharArrayNodeFactory())

    @Operation fun putAb(): Int? = tree.put("ab", 2)
    @Operation fun getAb(): Int? = tree.getValueForExactKey("ab")
    @Operation fun keysEndingWithAb(): List<String> = tree.getKeysEndingWith("ab").map { it.toString() }.sorted()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSuffixTreePutVisibilityTest::putAb) }
                    thread {
                        actor(FindingSuffixTreePutVisibilityTest::getAb)
                        actor(FindingSuffixTreePutVisibilityTest::keysEndingWithAb)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

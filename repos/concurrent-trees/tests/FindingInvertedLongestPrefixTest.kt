// concurrent-trees 2.6.1 — ConcurrentInvertedRadixTree.getLongestKeyPrefixing returns a key that was removed before
// a longer matching key was removed: a result that no version of the tree gives.
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import com.googlecode.concurrenttrees.radixinverted.ConcurrentInvertedRadixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Tree {a, abc, abcd, abd, ae}: root -> a -> [b (split node, no value) -> [c -> [d], d], e].
 * The writer removes "a" (the node is cloned without its value, the clone shares the child "b"),
 * then "abc" (the node "c" is merged with its only child into "cd", written into the slot of the shared "b").
 * The reader scans the document "abcx".
 */
class FindingInvertedLongestPrefixTest {
    private val tree = ConcurrentInvertedRadixTree<Int>(DefaultCharArrayNodeFactory()).apply {
        put("a", 1); put("abc", 1); put("abcd", 1); put("abd", 1); put("ae", 1)
    }

    @Operation fun removeA(): Boolean = tree.remove("a")
    @Operation fun removeAbc(): Boolean = tree.remove("abc")
    @Operation fun longest(): String? = tree.getLongestKeyPrefixing("abcx")?.toString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingInvertedLongestPrefixTest::longest) }
                    thread {
                        actor(FindingInvertedLongestPrefixTest::removeA)
                        actor(FindingInvertedLongestPrefixTest::removeAbc)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

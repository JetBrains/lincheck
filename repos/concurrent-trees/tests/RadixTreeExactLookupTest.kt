// concurrent-trees 2.6.1 — ConcurrentRadixTree: exact-key lookups against the two removals of
// FindingInvertedLongestPrefixTest (the reader may walk through the detached copy of "a" into the shared node "b").
import com.googlecode.concurrenttrees.radix.ConcurrentRadixTree
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Tree {a, abc, abcd, abd, ae}: root -> a -> [b (split node) -> [c -> [d], d], e]. */
class RadixTreeExactLookupTest {
    private val tree = ConcurrentRadixTree<Int>(DefaultCharArrayNodeFactory()).apply {
        put("a", 1); put("abc", 1); put("abcd", 1); put("abd", 1); put("ae", 1)
    }

    @Operation fun removeA(): Boolean = tree.remove("a")
    @Operation fun removeAbc(): Boolean = tree.remove("abc")
    @Operation fun getA(): Int? = tree.getValueForExactKey("a")
    @Operation fun getAbc(): Int? = tree.getValueForExactKey("abc")
    @Operation fun getAbcd(): Int? = tree.getValueForExactKey("abcd")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            // Bounded so that the lock-heavy exploration ends within the 120 s checker timeout.
            invocationsPerScenario = 500
            addCustomScenario {
                parallel {
                    thread {
                        actor(RadixTreeExactLookupTest::getAbc)
                        actor(RadixTreeExactLookupTest::getAbcd)
                        actor(RadixTreeExactLookupTest::getA)
                    }
                    thread { actor(RadixTreeExactLookupTest::removeA); actor(RadixTreeExactLookupTest::removeAbc) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

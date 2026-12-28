// Verifier's check for F1 (concurrent-trees 2.6.1): the same tree and the same two removals as
// FindingInvertedLongestPrefixTest, but remove("a") returns before the scan starts (same thread, program order),
// and only remove("abc") overlaps the scan. If the scan can only miss writes that overlap it, it returns "abc" or
// null here and never "a".
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import com.googlecode.concurrenttrees.radixinverted.ConcurrentInvertedRadixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Tree {a, abc, abcd, abd, ae}: root -> a -> [b (split node, no value) -> [c -> [d], d], e]. */
class VerifyLongestPrefixAfterRemoveTest {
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
                    thread {
                        actor(VerifyLongestPrefixAfterRemoveTest::removeA)
                        actor(VerifyLongestPrefixAfterRemoveTest::longest)
                    }
                    thread { actor(VerifyLongestPrefixAfterRemoveTest::removeAbc) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

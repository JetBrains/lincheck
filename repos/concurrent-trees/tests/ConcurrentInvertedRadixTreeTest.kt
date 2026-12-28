// concurrent-trees 2.6.1 — ConcurrentInvertedRadixTree: the radix tree plus single-path document scans
// (getLongestKeyPrefixing / getValueForLongestKeyPrefixing) that walk down from the root without a lock.
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import com.googlecode.concurrenttrees.radixinverted.ConcurrentInvertedRadixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

fun invertedKey(i: Int): String = when (i) {
    0 -> "a"
    1 -> "ab"
    2 -> "abc"
    else -> "abcd"
}

fun invertedDocument(i: Int): String = if (i == 0) "abcx" else "abcdx"

/**
 * Tree {a, abc, abcd, abd, ae} (all = 1): root -> a -> [b (split node) -> [c -> [d], d], e].
 * Writers put and remove keys on the path of the documents; readers look keys up exactly and scan the documents
 * for their longest key prefix.
 */
@Param(name = "key", gen = IntGen::class, conf = "0:3")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
@Param(name = "doc", gen = IntGen::class, conf = "0:1")
class ConcurrentInvertedRadixTreeTest {
    private val tree = ConcurrentInvertedRadixTree<Int>(DefaultCharArrayNodeFactory()).apply {
        put("a", 1); put("abc", 1); put("abcd", 1); put("abd", 1); put("ae", 1)
    }

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = tree.put(invertedKey(k), v)
    @Operation fun remove(@Param(name = "key") k: Int): Boolean = tree.remove(invertedKey(k))
    @Operation fun get(@Param(name = "key") k: Int): Int? = tree.getValueForExactKey(invertedKey(k))
    @Operation fun longest(@Param(name = "doc") d: Int): String? =
        tree.getLongestKeyPrefixing(invertedDocument(d))?.toString()
    @Operation fun longestValue(@Param(name = "doc") d: Int): Int? =
        tree.getValueForLongestKeyPrefixing(invertedDocument(d))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // Lock-heavy writes make every explored execution slow under the experimental checker:
            // ConcurrentRadixTreeTest timed out at 120 s with 8 x 1000 and 3 x 200 (see RESULT.md).
            randomScenarios = 2
            invocationsPerScenario = 100
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// concurrent-trees 2.6.1 — ConcurrentRadixTree: writers serialise on a tree-level ReentrantLock and swap one
// pre-built node into a volatile root or an AtomicReferenceArray child slot; readers take no lock.
import com.googlecode.concurrenttrees.radix.ConcurrentRadixTree
import com.googlecode.concurrenttrees.radix.node.concrete.DefaultCharArrayNodeFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Keys that split ("a", "ac"), extend ("abc") and replace ("ab") the edge of the initial key "ab". */
fun radixKey(i: Int): String = when (i) {
    0 -> "a"
    1 -> "ab"
    2 -> "abc"
    else -> "ac"
}

/**
 * Single-key operations of `ConcurrentRadixTree` ("supports lock-free concurrent reads, and allows items to be added
 * to and to be removed from the tree atomically"): put, putIfAbsent and remove from any thread,
 * exact-match lookups from any thread. The lazy prefix iterables are tested separately (`RadixTreePrefixScanTest`).
 */
@Param(name = "key", gen = IntGen::class, conf = "0:3")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class ConcurrentRadixTreeTest {
    private val tree = ConcurrentRadixTree<Int>(DefaultCharArrayNodeFactory()).apply { put("ab", 1) }

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = tree.put(radixKey(k), v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        tree.putIfAbsent(radixKey(k), v)
    @Operation fun remove(@Param(name = "key") k: Int): Boolean = tree.remove(radixKey(k))
    @Operation fun get(@Param(name = "key") k: Int): Int? = tree.getValueForExactKey(radixKey(k))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // Lock-heavy writes make every explored execution slow under the experimental checker:
            // 8 x 1000 timed out at 120 s under all three checkers; this 3 x 200 still times out under sc and jmm
            // (jmm finishes two of the three scenarios), see RESULT.md.
            randomScenarios = 3
            invocationsPerScenario = 200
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

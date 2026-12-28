// GraalVM SDK 25.6.5.1 — org.graalvm.collections.LockFreePrefixTree with the HeapAllocator: a lock-free trie whose
// children live in an AtomicReferenceArray, linear (2 -> 4 -> 8 slots) and then a hash table (16, 32, ...) that grows
// by freezing every empty slot and copying (freezeHash, tryResizeHash). Node.at(key) returns the existing child or
// inserts one; incValue/value are the node's AtomicLong. Linearizability of per-key counters, random scenarios
// (keys 2-5: the linear arrays grow 2 -> 4 -> 8); the conversion to a hash table is in LockFreePrefixTreeGrowTest.
import org.graalvm.collections.LockFreePrefixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.LongGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = LongGen::class, conf = "2:5")
class LockFreePrefixTreeTest {
    private val tree = LockFreePrefixTree(LockFreePrefixTree.HeapAllocator())

    @Operation fun inc(@Param(name = "key") key: Long): Long = tree.root().at(tree.allocator(), key).incValue()
    @Operation fun get(@Param(name = "key") key: Long): Long = tree.root().at(tree.allocator(), key).value()

    /** Two levels: the child `key` of the child 2. */
    @Operation fun incPath(@Param(name = "key") key: Long): Long =
        tree.root().at(tree.allocator(), 2L).at(tree.allocator(), key).incValue()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

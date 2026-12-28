// GraalVM SDK 25.6.5.1 — org.graalvm.collections.LockFreePrefixTree: the conversion of a full 8-slot linear
// children array into a 16-slot hash table (tryResizeLinear, LockFreePrefixTree.java:274-290) by two threads at once.
// The keys 2-11 hash to different slots of the 16-slot table except 2 and 9 (hash(), lines 378-383), so probing stays
// short and the explored executions stay small enough for the experimental checker.
// (The hash-table growth by freezing, tryResizeHash, needs eleven colliding keys before the parallel part; that
// scenario ran under classic only, see RESULT.md.)
import org.graalvm.collections.LockFreePrefixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.LongGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = LongGen::class, conf = "2:11")
class LockFreePrefixTreeGrowTest {
    private val tree = LockFreePrefixTree(LockFreePrefixTree.HeapAllocator())

    @Operation fun inc(@Param(name = "key") key: Long): Long = tree.root().at(tree.allocator(), key).incValue()
    @Operation fun get(@Param(name = "key") key: Long): Long = tree.root().at(tree.allocator(), key).value()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            // Eight children fill the linear arrays (2 -> 4 -> 8 slots); both threads then find the array full,
            // convert it to a hash table, race on the CAS of the children reference and insert into the table.
            addCustomScenario {
                initial { for (k in 2L..9L) actor(LockFreePrefixTreeGrowTest::inc, k) }
                parallel {
                    thread { actor(LockFreePrefixTreeGrowTest::inc, 10L); actor(LockFreePrefixTreeGrowTest::get, 9L) }
                    thread { actor(LockFreePrefixTreeGrowTest::inc, 11L); actor(LockFreePrefixTreeGrowTest::inc, 10L) }
                }
                post { actor(LockFreePrefixTreeGrowTest::get, 11L); actor(LockFreePrefixTreeGrowTest::get, 2L) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

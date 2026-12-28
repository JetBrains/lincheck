// GraalVM SDK 25.6.5.1 — org.graalvm.collections.LockFreePrefixTree: hash-table growth by freezing
// (tryResizeHash/freezeHash, LockFreePrefixTree.java:328-349) by two threads at once. The keys 30 ... 232 all hash to
// slot 0 of a 16-slot table (hash(), lines 378-383). Eleven of them fill the linear arrays, convert the node to a hash
// table and occupy slots 0-10; the twelfth key needs more than MAX_HASH_SKIPS = 10 skips (line 310), so both threads
// freeze the table (every empty slot CASed to FROZEN_NODE) and copy it into a 32-slot one concurrently.
// This scenario was first part of LockFreePrefixTreeTest (logs LockFreePrefixTreeTest-v1.*), where sc and jmm timed
// out on it with 1000 invocations; here it runs alone with fewer invocations.
import org.graalvm.collections.LockFreePrefixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LockFreePrefixTreeFreezeTest {
    private val tree = LockFreePrefixTree(LockFreePrefixTree.HeapAllocator())

    @Operation fun inc(key: Long): Long = tree.root().at(tree.allocator(), key).incValue()
    @Operation fun get(key: Long): Long = tree.root().at(tree.allocator(), key).value()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            addCustomScenario {
                initial {
                    for (k in longArrayOf(30, 49, 55, 68, 79, 98, 115, 156, 175, 191, 197)) actor(LockFreePrefixTreeFreezeTest::inc, k)
                }
                parallel {
                    thread { actor(LockFreePrefixTreeFreezeTest::inc, 216L); actor(LockFreePrefixTreeFreezeTest::get, 30L) }
                    thread { actor(LockFreePrefixTreeFreezeTest::inc, 232L); actor(LockFreePrefixTreeFreezeTest::inc, 216L) }
                }
                post { actor(LockFreePrefixTreeFreezeTest::get, 232L); actor(LockFreePrefixTreeFreezeTest::get, 197L) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

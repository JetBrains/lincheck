// GraalVM SDK 25.6.5.1 — org.graalvm.collections.SeqLockPrefixTree: Node.at(key) first searches the children
// without a lock under a seqlock (volatile seqlock, keys and children array references, plain array slots;
// findChildLockFree, SeqLockPrefixTree.java:172-187) and falls back to the synchronized tryAddChild. Children are
// kept in a linear array (3 -> 6 slots) and then a hash table (16, 32, ...). Linearizability of per-key counters.
import org.graalvm.collections.SeqLockPrefixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.LongGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = LongGen::class, conf = "2:5")
class SeqLockPrefixTreeTest {
    private val tree = SeqLockPrefixTree()

    @Operation fun inc(@Param(name = "key") key: Long): Long = tree.root().at(key).incValue()
    @Operation fun get(@Param(name = "key") key: Long): Long = tree.root().at(key).value()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // Lock-free lookups while the writer grows the linear array and converts it to a hash table:
            // five children fill the 6-slot linear array but one; the writer adds the sixth and then the seventh
            // (convertToHashNode, lines 263-266), the reader looks up old and new keys meanwhile.
            addCustomScenario {
                initial { for (k in 2L..6L) actor(SeqLockPrefixTreeTest::inc, k) }
                parallel {
                    thread { actor(SeqLockPrefixTreeTest::inc, 7L); actor(SeqLockPrefixTreeTest::inc, 8L) }
                    thread { actor(SeqLockPrefixTreeTest::get, 2L); actor(SeqLockPrefixTreeTest::inc, 8L); actor(SeqLockPrefixTreeTest::get, 6L) }
                }
                post { actor(SeqLockPrefixTreeTest::get, 8L); actor(SeqLockPrefixTreeTest::get, 7L) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

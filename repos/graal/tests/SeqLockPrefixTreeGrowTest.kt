// GraalVM SDK 25.6.5.1 — org.graalvm.collections.SeqLockPrefixTree, reduced: one lock-free reader against a writer
// that grows the children arrays. Three children fill the initial 3-slot linear arrays; inc(5) doubles them
// (addChildToLinearNode, SeqLockPrefixTree.java:261-281: new arrays copied with plain stores, published through the
// volatile keys/children fields, then the new slot written with plain stores inside the seqlock's odd phase) while
// the reader runs findChildLockFree (lines 172-187) for an old and the new key. SeqLockPrefixTreeTest is the full
// version; it timed out under sc/jmm (synchronized code is slow under the experimental checker).
import org.graalvm.collections.SeqLockPrefixTree
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.LongGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = LongGen::class, conf = "2:5")
class SeqLockPrefixTreeGrowTest {
    private val tree = SeqLockPrefixTree()

    @Operation fun inc(@Param(name = "key") key: Long): Long = tree.root().at(key).incValue()
    @Operation fun get(@Param(name = "key") key: Long): Long = tree.root().at(key).value()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            addCustomScenario {
                initial { for (k in 2L..4L) actor(SeqLockPrefixTreeGrowTest::inc, k) }
                parallel {
                    thread { actor(SeqLockPrefixTreeGrowTest::inc, 5L) }
                    thread { actor(SeqLockPrefixTreeGrowTest::get, 2L); actor(SeqLockPrefixTreeGrowTest::get, 5L) }
                }
                post { actor(SeqLockPrefixTreeGrowTest::get, 5L) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

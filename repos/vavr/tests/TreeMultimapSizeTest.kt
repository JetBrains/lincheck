// Vavr 1.1.0 — the same size cache as MultimapSizeTest (AbstractMultimap.java:62, 232-238), reached through
// TreeMultimap, whose TreeMap iterates with an anonymous RedBlackTree iterator (RedBlackTree.java:278-298)
// instead of the HashArrayMappedTrie's `nodes().map(lambda)` (HashArrayMappedTrie.java:226), where
// MultimapSizeTest failed with replay errors under sc and jmm.
import io.vavr.collection.TreeMultimap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
class TreeMultimapSizeTest {
    private val multimap: TreeMultimap<Int, Int> = TreeMultimap.withSeq<Int>().of(2, 20, 2, 21, 3, 30)

    @Operation fun size(): Int = multimap.size()
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = multimap.containsKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(TreeMultimapSizeTest::size) }
                    thread { actor(TreeMultimapSizeTest::size); actor(TreeMultimapSizeTest::size) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

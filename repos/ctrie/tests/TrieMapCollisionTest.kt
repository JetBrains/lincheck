// java-concurrent-hash-trie-map 0.2.23 — TrieMap with keys whose hash codes collide on all 32 bits: they end in a
// list node (LNode) that holds a ListMap chain. ListMap.next is a plain, non-final field (ListMap.java:18) — in
// Scala's immutable ListMap it is final — and ListMap.remove0 writes it after construction (ListMap.java:149, 158).
// A new chain reaches other threads only inside a new LNode installed by GCAS (a CAS of the volatile
// INodeBase.mainnode), so the publication should be safe; this test checks that under the relaxed model.
//
// Only put/get/remove/size: putIfAbsent and replace are broken sequentially on an LNode (see RESULT.md, Notes);
// with the default sequential specification (this class, run sequentially) such a deterministic defect cannot show.
// Keys are created once in the constructor, so every operation uses the identical key instance.
import com.romix.scala.collection.concurrent.TrieMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

@Param(name = "key", gen = IntGen::class, conf = "0:2")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class TrieMapCollisionTest {
    private val map: ConcurrentMap<CollidingKey, Int> = TrieMap()
    private val keys = arrayOf(CollidingKey(2), CollidingKey(3), CollidingKey(4))

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(keys[k], v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(keys[k])
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(keys[k])
    @Operation fun size(): Int = map.size

    private fun base() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    private fun parts() = listOf(
        // Two keys in an LNode; one thread adds a third and removes the first (ListMap.remove0 rebuilds the chain),
        // the other reads the new key and an old one.
        HuntPart("lnode-insert-remove-vs-get", 60_000) { base().apply { scenarioGeneration { addCustomScenario {
            initial { actor(TrieMapCollisionTest::put, 0, 1); actor(TrieMapCollisionTest::put, 1, 2) }
            parallel {
                thread { actor(TrieMapCollisionTest::put, 2, 3); actor(TrieMapCollisionTest::remove, 0) }
                thread { actor(TrieMapCollisionTest::get, 2); actor(TrieMapCollisionTest::get, 1) }
            }
            post { actor(TrieMapCollisionTest::size) }
        } } } },
        // The second key turns a single SNode into an LNode (CNode.dual, TrieMap.java:953-972) while the other
        // thread removes the first key and reads the second.
        HuntPart("dual-vs-remove", 60_000) { base().apply { scenarioGeneration { addCustomScenario {
            initial { actor(TrieMapCollisionTest::put, 0, 1) }
            parallel {
                thread { actor(TrieMapCollisionTest::put, 1, 2) }
                thread { actor(TrieMapCollisionTest::remove, 0); actor(TrieMapCollisionTest::get, 1) }
            }
            post { actor(TrieMapCollisionTest::get, 0); actor(TrieMapCollisionTest::size) }
        } } } },
        HuntPart("random-3x400", 60_000) { base().apply { scenarioGeneration { randomScenarios = 3 } } },
    )

    @Test fun classic() = runHuntParts(parts()) { Lincheck.runConcurrentTest(it, this::class.java) }
    @Test fun sc() = runHuntParts(parts()) { it.model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() = runHuntParts(parts()) { it.model(Model.JMM).checkOrFail(this::class.java) }

    companion object { init { CtrieWarmUp.ensure() } }
}

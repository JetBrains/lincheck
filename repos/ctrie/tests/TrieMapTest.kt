// java-concurrent-hash-trie-map 0.2.23 — com.romix.scala.collection.concurrent.TrieMap, the Java port of Scala's
// Ctrie, checked for linearizability under sequential consistency and under the relaxed Java memory model.
//
// Contract: README "A concurrent hash-trie or Ctrie is a concurrent thread-safe lock-free implementation of a hash
// array mapped trie. [...] It supports O(1), atomic, lock-free snapshots which are used to implement linearizable
// lock-free size, iterator and clear operations." and "Can be used as a drop-in replacement for usual Java maps,
// including ConcurrentHashMap."; readOnlySnapshot (TrieMap.java:1284-1286): "Returns a read-only snapshot of this
// TrieMap. This operation is lock-free and linearizable."
//
// Keys are the Integers 2 and 32 (from the boxing cache, hence identical on every call): they share root slot 2 and
// split at level 5 (see Key in CtrieSupport.kt), so a removal contracts the second-level node through a tomb node
// (TNode), and a snapshot renews generations below the root. This test checks the GCAS / RDCSS machinery of the port.
import com.romix.scala.collection.concurrent.TrieMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

@Param(name = "key", gen = IntGen::class, conf = "1:2")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class TrieMapTest {
    private val trie = TrieMap<Int, Int>()
    private val map: ConcurrentMap<Int, Int> = trie

    /** Key index 1 is the key 2, key index 2 is the key 32. */
    private fun key(i: Int): Int = if (i == 1) 2 else 32

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(key(k), v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(key(k))
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(key(k))
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        map.putIfAbsent(key(k), v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(key(k), v)
    @Operation fun size(): Int = map.size
    @Operation fun clear() { map.clear() }

    /** Both keys read from one read-only snapshot, encoded as 10 * value(2) + value(32), 0 for an absent key. */
    @Operation fun snapshot(): Int {
        val view: Map<Int, Int> = trie.readOnlySnapshot()
        return 10 * (view[2] ?: 0) + (view[32] ?: 0)
    }

    private fun base() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    private fun parts() = listOf(
        // A snapshot taken while one key is added and the other removed sees {2}, {2, 32} or {32}, never {}.
        HuntPart("snapshot-vs-updates", 70_000) { base().apply { scenarioGeneration { addCustomScenario {
            initial { actor(TrieMapTest::put, 1, 1) }
            parallel {
                thread { actor(TrieMapTest::put, 2, 2); actor(TrieMapTest::remove, 1) }
                thread { actor(TrieMapTest::snapshot) }
            }
            post { actor(TrieMapTest::snapshot) }
        } } } },
        // A removal that tombs the second-level node races with an insertion into and a lookup through that node.
        HuntPart("tomb-vs-insert", 70_000) { base().apply { scenarioGeneration { addCustomScenario {
            initial { actor(TrieMapTest::put, 1, 1); actor(TrieMapTest::put, 2, 2) }
            parallel {
                thread { actor(TrieMapTest::remove, 1) }
                thread { actor(TrieMapTest::put, 1, 3); actor(TrieMapTest::get, 2) }
            }
            post { actor(TrieMapTest::size); actor(TrieMapTest::snapshot) }
        } } } },
        // size() takes a snapshot (new generation); updates begun in the old one must abort (FailedNode) and retry.
        HuntPart("size-vs-updates", 70_000) { base().apply { scenarioGeneration { addCustomScenario {
            initial { actor(TrieMapTest::put, 1, 1); actor(TrieMapTest::put, 2, 2) }
            parallel {
                thread { actor(TrieMapTest::size); actor(TrieMapTest::replace, 1, 2) }
                thread { actor(TrieMapTest::remove, 2); actor(TrieMapTest::size) }
            }
            post { actor(TrieMapTest::snapshot) }
        } } } },
        // clear() replaces the root (RDCSS) while another thread inserts conditionally.
        HuntPart("clear-vs-putIfAbsent", 70_000) { base().apply { scenarioGeneration { addCustomScenario {
            initial { actor(TrieMapTest::put, 1, 1) }
            parallel {
                thread { actor(TrieMapTest::clear); actor(TrieMapTest::get, 2) }
                thread { actor(TrieMapTest::putIfAbsent, 2, 2); actor(TrieMapTest::putIfAbsent, 1, 3) }
            }
            post { actor(TrieMapTest::snapshot) }
        } } } },
        HuntPart("random-3x300", 60_000) { base().apply { scenarioGeneration { randomScenarios = 3 } } },
    )

    @Test fun classic() = runHuntParts(parts()) { Lincheck.runConcurrentTest(it, this::class.java) }
    @Test fun sc() = runHuntParts(parts()) { it.model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() = runHuntParts(parts()) { it.model(Model.JMM).checkOrFail(this::class.java) }

    companion object { init { CtrieWarmUp.ensure() } }
}

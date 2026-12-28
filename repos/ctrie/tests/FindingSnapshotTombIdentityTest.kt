// java-concurrent-hash-trie-map 0.2.23 — a get on a read-only snapshot returns null for a key that is present,
// when the snapshot is taken while a removal of another key has left a tomb node (TNode) for it:
// INode.cleanReadOnly compares the keys by reference (`tn.k == k`, TrieMap.java:465), where Scala compares them
// with `==` (equals). Keys are fresh, equal instances (Key in CtrieSupport.kt); with keys from the Integer cache
// (TrieMapTest) the defect is invisible.
import com.romix.scala.collection.concurrent.TrieMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingSnapshotTombIdentityTest {
    private val trie = TrieMap<Key, Int>()
    private val map: ConcurrentMap<Key, Int> = trie

    @Operation fun put(k: Int, v: Int): Int? = map.put(Key(k), v)
    @Operation fun remove(k: Int): Int? = map.remove(Key(k))

    /** `get` on a read-only snapshot taken by this operation. */
    @Operation fun snapshotGet(k: Int): Int? {
        val view: Map<Key, Int> = trie.readOnlySnapshot()
        return view[Key(k)]
    }

    // Keys 2 and 32 share the root slot and live in a second-level node. Key 2 is never removed,
    // so every snapshot must map it to 20.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(FindingSnapshotTombIdentityTest::put, 2, 20)
                    actor(FindingSnapshotTombIdentityTest::put, 32, 320)
                }
                parallel {
                    thread { actor(FindingSnapshotTombIdentityTest::remove, 32) }
                    thread { actor(FindingSnapshotTombIdentityTest::snapshotGet, 2) }
                }
                post { actor(FindingSnapshotTombIdentityTest::snapshotGet, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { CtrieWarmUp.ensure() } }
}

// Apache Ignite 2.18.0 — org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap (ConcurrentLinkedHashMap
// with maxCap, SINGLE_Q policy): a put() that overwrites the eldest key while another put() is evicting it leaves the
// map above its bound, and the overwritten key is never evicted afterwards.
// checkRemoveEldestEntry() runs outside the segment lock: it polls the eldest entry from the order queue, reads its
// value and then removes the key only if it still maps to that value. An overwrite in between makes the removal fail,
// and the entry, already polled from the queue, is no longer in the queue at all.
import org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBoundedMapPinnedEntryTest {
    // At most one mapping; two segments (key 2 in segment 0, key 3 in segment 1).
    private val map = GridBoundedConcurrentLinkedHashMap<Int, Int>(1, 2, 0.75f, 2)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map[k]

    // {2=1}; one thread inserts key 3 (and evicts the eldest key, 2), the other overwrites key 2.
    // Sequentially either put(2, 2) comes first (returns 1, then key 2 is evicted: {3=1})
    // or put(3, 1) comes first (key 2 is evicted, put(2, 2) returns null and evicts key 3: {2=2}).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingBoundedMapPinnedEntryTest::put, 2, 1) }
                parallel {
                    thread { actor(FindingBoundedMapPinnedEntryTest::put, 3, 1) }
                    thread { actor(FindingBoundedMapPinnedEntryTest::put, 2, 2) }
                }
                post { actor(FindingBoundedMapPinnedEntryTest::get, 2); actor(FindingBoundedMapPinnedEntryTest::get, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = GridBoundedConcurrentLinkedHashMap<Int, Int>(1, 2, 0.75f, 2)
            warm.put(2, 1); warm.put(3, 1)
            check(warm[2] == null && warm[3] == 1 && warm.put(3, 2) == 1)
        }
    }
}

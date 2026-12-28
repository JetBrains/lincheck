// Apache Ignite 2.18.0 — org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap (ConcurrentLinkedHashMap
// with maxCap, SINGLE_Q policy): after replace() of a key whose bin entry was cloned, the key is never evicted and the
// map stays above its bound. Single-threaded.
// The order queue holds the original HashEntry objects. removeLocked() (and rehash()) replace the entries in front of
// a removed one by clones that share the queue node; put() on an existing key updates the value of both the clone
// and the queued original, replace() only that of the clone. Eviction removes the eldest key only if it still maps
// to the value of the queued entry, so it fails for the replaced key, which has already left the queue.
// The default specification (the test class run sequentially) would share the bug: this test uses an explicit
// specification, a java.util.LinkedHashMap that evicts its eldest key when an insert exceeds the bound.
import org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val MAX = 2

/** Sequential specification: insertion-ordered, an insert of a new key beyond [MAX] evicts the eldest key. */
class BoundedMapSpec {
    private val m = LinkedHashMap<Int, Int>()

    fun put(k: Int, v: Int): Int? {
        val old = m.put(k, v)
        if (old == null) while (m.size > MAX) m.remove(m.keys.first())
        return old
    }
    fun replace(k: Int, v: Int): Int? = if (m.containsKey(k)) m.put(k, v) else null
    fun remove(k: Int): Int? = m.remove(k)
    fun get(k: Int): Int? = m[k]
    fun size(): Int = m.size
}

class FindingBoundedMapReplaceTest {
    // One segment, initial table of 4 bins: keys 3 and 8 share bin 3 (key 8 in front), 2 and 6 have bins of their own.
    private val map = GridBoundedConcurrentLinkedHashMap<Int, Int>(MAX, 4, 0.75f, 1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun replace(k: Int, v: Int): Int? = map.replace(k, v)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun get(k: Int): Int? = map[k]
    @Operation fun size(): Int = map.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            sequentialSpecification = BoundedMapSpec::class.java
            // 1. Control: the same steps with put(8, 9) instead of replace(8, 9); the specification must agree.
            addCustomScenario {
                initial {
                    actor(FindingBoundedMapReplaceTest::put, 3, 1)
                    actor(FindingBoundedMapReplaceTest::put, 8, 1)
                    actor(FindingBoundedMapReplaceTest::remove, 3)      // clones the entry of key 8
                    actor(FindingBoundedMapReplaceTest::put, 8, 9)
                    actor(FindingBoundedMapReplaceTest::put, 2, 1)
                    actor(FindingBoundedMapReplaceTest::put, 6, 1)      // over the bound: evicts key 8
                }
                parallel { thread { actor(FindingBoundedMapReplaceTest::get, 8); actor(FindingBoundedMapReplaceTest::size) } }
            }
            // 2. The finding: replace(8, 9) instead of put(8, 9); expected get(8) = null and size() = 2.
            addCustomScenario {
                initial {
                    actor(FindingBoundedMapReplaceTest::put, 3, 1)
                    actor(FindingBoundedMapReplaceTest::put, 8, 1)
                    actor(FindingBoundedMapReplaceTest::remove, 3)
                    actor(FindingBoundedMapReplaceTest::replace, 8, 9)
                    actor(FindingBoundedMapReplaceTest::put, 2, 1)
                    actor(FindingBoundedMapReplaceTest::put, 6, 1)
                }
                parallel { thread { actor(FindingBoundedMapReplaceTest::get, 8); actor(FindingBoundedMapReplaceTest::size) } }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = GridBoundedConcurrentLinkedHashMap<Int, Int>(MAX, 4, 0.75f, 1)
            warm.put(2, 1); warm.put(3, 1)
            check(warm.replace(2, 5) == 1 && warm.remove(3) == 1 && warm[2] == 5 && warm.size == 1)
        }
    }
}

// Apache Ignite 2.18.0 — org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap: two concurrent inserts
// into a full map can both evict, so the map ends with fewer entries than its bound and loses a fresh entry.
// checkRemoveEldestEntry() reads the size once (LongAdder sum) and polls one entry per excess, outside any lock.
import org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBoundedMapOverEvictTest {
    // At most two mappings; two segments (keys 2, 4 in segment 0; keys 3, 5 in segment 1).
    private val map = GridBoundedConcurrentLinkedHashMap<Int, Int>(2, 2, 0.75f, 2)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map[k]

    // {2, 3} (full); the threads insert 4 and 5. In both sequential orders the map ends as {4, 5}.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingBoundedMapOverEvictTest::put, 2, 1); actor(FindingBoundedMapOverEvictTest::put, 3, 1) }
                parallel {
                    thread { actor(FindingBoundedMapOverEvictTest::put, 4, 1) }
                    thread { actor(FindingBoundedMapOverEvictTest::put, 5, 1) }
                }
                post { actor(FindingBoundedMapOverEvictTest::get, 4); actor(FindingBoundedMapOverEvictTest::get, 5) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = GridBoundedConcurrentLinkedHashMap<Int, Int>(2, 2, 0.75f, 2)
            for (k in 2..5) warm.put(k, 1)
            check(warm[2] == null && warm[3] == null && warm[4] == 1 && warm[5] == 1)
        }
    }
}

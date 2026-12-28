// Verifier's follow-up to FindingBoundedMapPinnedEntryTest (F3): the same race, then one more insert after the
// parallel part. If key 2 has left the eviction queue, the insert of key 4 evicts key 4 itself and key 2 stays.
import org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyBoundedMapPinnedForeverTest {
    // At most one mapping; two segments, as in FindingBoundedMapPinnedEntryTest.
    private val map = GridBoundedConcurrentLinkedHashMap<Int, Int>(1, 2, 0.75f, 2)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map[k]

    // Every sequential order ends the parallel part with one entry; put(4, 1) then evicts it: {4=1}.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(VerifyBoundedMapPinnedForeverTest::put, 2, 1) }
                parallel {
                    thread { actor(VerifyBoundedMapPinnedForeverTest::put, 3, 1) }
                    thread { actor(VerifyBoundedMapPinnedForeverTest::put, 2, 2) }
                }
                post {
                    actor(VerifyBoundedMapPinnedForeverTest::put, 4, 1)
                    actor(VerifyBoundedMapPinnedForeverTest::get, 2)
                    actor(VerifyBoundedMapPinnedForeverTest::get, 3)
                    actor(VerifyBoundedMapPinnedForeverTest::get, 4)
                }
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

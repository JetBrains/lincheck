// high-scale-lib 1.1.4 — NonBlockingHashMapLong.get reads _keys[idx] and _vals[idx] with plain loads (the volatile read
// of _newchm comes after them, and only on a hit): the same message-passing shape as FindingNbhmGetMessagePassingTest.
// Keys 1 and 2 land in slots 1 and 2 of the default 16-slot table. Calls go through the ConcurrentMap<Long, V> view
// (Kotlin cannot pick between the long and Long overloads); they end in put(long, V) and get(long).
import org.cliffc.high_scale_lib.NonBlockingHashMapLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingNbhmlGetMessagePassingTest {
    private val map: ConcurrentMap<Long, Int> = NonBlockingHashMapLong<Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k.toLong(), v)
    @Operation fun get(k: Int): Int? = map.get(k.toLong())

    // One thread puts key 1 and then key 2; the other gets key 2 and then key 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingNbhmlGetMessagePassingTest::put, 1, 1); actor(FindingNbhmlGetMessagePassingTest::put, 2, 2) }
                    thread { actor(FindingNbhmlGetMessagePassingTest::get, 2); actor(FindingNbhmlGetMessagePassingTest::get, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm: ConcurrentMap<Long, Int> = NonBlockingHashMapLong<Int>()
            warm.put(1L, 1); warm.put(2L, 2)
            check(warm.get(2L) == 2 && warm.get(1L) == 1)
        }
    }
}

// high-scale-lib 1.1.4 — NonBlockingHashMap.get reads the key and value slots with plain loads (the volatile read of
// _newkvs comes after them): a reader can see the second of two puts of one thread and miss the first.
// Keys 1 and 2 land in slots 10 and 31 of the default 32-pair table (no reprobing).
import org.cliffc.high_scale_lib.NonBlockingHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingNbhmGetMessagePassingTest {
    private val map = NonBlockingHashMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    // One thread puts key 1 and then key 2; the other gets key 2 and then key 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingNbhmGetMessagePassingTest::put, 1, 1); actor(FindingNbhmGetMessagePassingTest::put, 2, 2) }
                    thread { actor(FindingNbhmGetMessagePassingTest::get, 2); actor(FindingNbhmGetMessagePassingTest::get, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = NonBlockingHashMap<Int, Int>()
            warm.put(1, 1); warm.put(2, 2)
            check(warm.get(2) == 2 && warm.get(1) == 1)
        }
    }
}

// Ehcache 3.12.0 — ConcurrentHashMap fork: get() of a key that is in the map all the time returns null while
// another thread's put resizes the table (scenario 1 of ChmResizeTest, alone).
// The reader reaches the bin's new copy through the ForwardingNode with two plain tabAt reads
// (Unsafe.getObject, ConcurrentHashMap.java:789) and reads the copy's volatile val before its constructor's write.
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingChmResizeGetTest {
    // 2 bins, resize threshold 2: the second key starts a resize to 4 bins.
    private val map = ConcurrentHashMap<Int, Int>(1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingChmResizeGetTest::put, 2, 20) }
                parallel {
                    thread { actor(FindingChmResizeGetTest::put, 3, 30) }
                    thread { actor(FindingChmResizeGetTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

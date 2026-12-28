// Ehcache 3.12.0 — ConcurrentHashMap fork: remove() of a key that is in the map while another thread's put resizes
// the table (scenario 2 of ChmResizeTest, alone: the jmm run of ChmResizeTest stopped at the failure of scenario 1).
// remove() meets the ForwardingNode, goes through helpTransfer (ConcurrentHashMap.java:2386) and retries on the
// new table, whose slot it reads with the plain tabAt (789); the post part reads the key back.
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ChmResizeRemoveTest {
    private val map = ConcurrentHashMap<Int, Int>(1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun remove(k: Int): Int? = map.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(ChmResizeRemoveTest::put, 2, 20) }
                parallel {
                    thread { actor(ChmResizeRemoveTest::put, 3, 30) }
                    thread { actor(ChmResizeRemoveTest::remove, 2) }
                }
                post { actor(ChmResizeRemoveTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

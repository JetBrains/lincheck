// Ehcache 3.12.0 — org.ehcache.impl.internal.concurrent.ConcurrentHashMap while the table is resized.
// new ConcurrentHashMap(1) starts with 2 bins and a resize threshold of 2 (ConcurrentHashMap.java:921-930, 2312-2330).
// The keys 2 and 3 both land in bin 0 (spread rotates the hash left by one, 717-727); put(3) appends to that bin
// and its addCount (2345-2380) starts transfer (2447): the bin is copied into the new table (setTabAt of nextTab[0]
// and nextTab[2], 2534-2535) and a ForwardingNode is put into the old slot (2536), all with putObjectVolatile.
// A reader that finds the ForwardingNode follows it to the new table (ForwardingNode.find, 2259-2283) and reads the
// new slot with tabAt, which in this fork is a plain Unsafe.getObject (789; the JDK uses an acquire load).
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ChmResizeTest {
    private val map = ConcurrentHashMap<Int, Int>(1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun remove(k: Int): Int? = map.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // 1. A get of a key that is present all the time, while another thread's put resizes the table.
            addCustomScenario {
                initial { actor(ChmResizeTest::put, 2, 20) }
                parallel {
                    thread { actor(ChmResizeTest::put, 3, 30) }
                    thread { actor(ChmResizeTest::get, 2) }
                }
            }
            // 2. A remove of that key during the resize: it meets the ForwardingNode and goes through helpTransfer.
            addCustomScenario {
                initial { actor(ChmResizeTest::put, 2, 20) }
                parallel {
                    thread { actor(ChmResizeTest::put, 3, 30) }
                    thread { actor(ChmResizeTest::remove, 2) }
                }
                post { actor(ChmResizeTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

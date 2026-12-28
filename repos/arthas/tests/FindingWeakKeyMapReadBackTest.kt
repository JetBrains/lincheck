// arthas-common 4.3.6 — ConcurrentWeakKeyHashMap: a reader's get(3) returns the value of a re-put entry and its
// next get(3) returns null, the state before the re-put. Only the relaxed model reports it: the second read of the
// plain table slot goes back to an older store than the first (read-read incoherence), which JAM21 allows and
// AArch64 and x86 do not (herd/WeakKeyMapGetReadBack.*).
import com.taobao.arthas.common.concurrent.ConcurrentWeakKeyHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingWeakKeyMapReadBackTest {
    // One segment of capacity 2: keys 2 and 3 share bin 1 (ConcurrentWeakKeyHashMapTest).
    private val map = ConcurrentWeakKeyHashMap<Int, Int>(2, 0.75f, 1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun remove(k: Int): Int? = map.remove(k)

    // The third custom scenario of ConcurrentWeakKeyHashMapTest. Sequentially, once get(3) has returned 2
    // (the re-put value), a later get(3) returns 2 as well.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingWeakKeyMapReadBackTest::put, 2, 1); actor(FindingWeakKeyMapReadBackTest::put, 3, 1) }
                parallel {
                    thread { actor(FindingWeakKeyMapReadBackTest::remove, 3); actor(FindingWeakKeyMapReadBackTest::put, 3, 2) }
                    thread { actor(FindingWeakKeyMapReadBackTest::get, 3); actor(FindingWeakKeyMapReadBackTest::get, 3) }
                }
                post { actor(FindingWeakKeyMapReadBackTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

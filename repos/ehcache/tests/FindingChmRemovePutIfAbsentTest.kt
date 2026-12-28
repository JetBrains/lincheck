// Ehcache 3.12.0 — ConcurrentHashMap fork: remove(3) reports null although it removes the mapping that a concurrent
// putIfAbsent(3, 3) has just installed (the failure ChmMapBasicTest found, alone; no resize involved).
// putIfAbsent CASes a new Node into the empty bin (casTabAt, ConcurrentHashMap.java:1048; the Node constructor writes
// the volatile val at 655). remove reads the bin with the plain tabAt (Unsafe.getObject, 789), locks the node (1151), re-reads
// the bin with tabAt and reads e.val (1160) before the constructor's write: oldVal = null, the node is unlinked anyway
// (setTabAt, 1169) and the null oldVal also skips addCount(-1) (1200-1202).
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingChmRemovePutIfAbsentTest {
    // The table is created here, so that no thread of the scenario races on initTable.
    private val map = ConcurrentHashMap<Int, Int>().also { it.put(9, 9); it.remove(9) }

    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(k: Int, v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingChmRemovePutIfAbsentTest::remove, 3) }
                    thread { actor(FindingChmRemovePutIfAbsentTest::putIfAbsent, 3, 3) }
                }
                post { actor(FindingChmRemovePutIfAbsentTest::get, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

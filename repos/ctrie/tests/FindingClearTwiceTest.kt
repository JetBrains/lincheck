// java-concurrent-hash-trie-map 0.2.23 — clear() can take effect twice and erase a put that ran in between.
// RDCSS_ROOT (TrieMap.java:1162-1169) reports success by reading desc.committed after RDCSS_Complete. When another
// thread completes the descriptor (CAS_ROOT(desc, nv), line 1137) and has not yet written committed = true
// (line 1138), the owner reads false, and clear() (lines 1314-1323) runs again on the new, already cleared root.
// Scala's TrieMap has the same code (RDCSS_ROOT and RDCSS_Complete, scala/scala 2.13.x); the first run's test of
// Scala's TrieMap used a clear-vs-put scenario whose outcomes all stay linearizable under a double clear.
import com.romix.scala.collection.concurrent.TrieMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingClearTwiceTest {
    private val map: ConcurrentMap<Int, Int> = TrieMap()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun clear() { map.clear() }

    // put(2, 3) returns null only if the clear came first; then the map must end with 2 -> 3.
    // If the put came first, it returns 1 and the map ends empty. Observed: null and an empty map.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingClearTwiceTest::put, 2, 1) }
                parallel {
                    thread { actor(FindingClearTwiceTest::clear) }
                    thread { actor(FindingClearTwiceTest::put, 2, 3) }
                }
                post { actor(FindingClearTwiceTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { CtrieWarmUp.ensure() } }
}

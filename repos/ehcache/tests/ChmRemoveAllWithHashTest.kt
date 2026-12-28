// Ehcache 3.12.0 — ConcurrentHashMap fork: removeAllWithHash (an Ehcache addition, ConcurrentHashMap.java:6454-6480)
// against compute on the same key. The classic run of ChmMapTest found an invalid interleaving in a random scenario
// and was still minimizing it (candidates "putIfAbsent(4, 3) before; removeAllWithHash(4) | compute(4, 2)" and
// "removeAllWithHash(4) | compute(4, 2)") when its 120-second timeout ended it; these are those two candidates.
// removeAllWithHash clears the bin under the lock of its head node and then loops until it finds the bin empty,
// so it can also remove (and return) a mapping that another thread inserted after its first removal.
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ChmRemoveAllWithHashTest {
    private val map = ConcurrentHashMap<Int, Int>()

    @Operation fun putIfAbsent(k: Int, v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    /** Inserts v when the key is absent and removes the mapping when it is present. */
    @Operation fun compute(k: Int, v: Int): Int? = map.compute(k) { _, old -> if (old == null) v else null }

    @Operation fun removeAllWithHash(k: Int): List<String> =
        map.removeAllWithHash(k.hashCode()).map { "${it.key}=${it.value}" }.sorted()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(ChmRemoveAllWithHashTest::putIfAbsent, 4, 3) }
                parallel {
                    thread { actor(ChmRemoveAllWithHashTest::removeAllWithHash, 4) }
                    thread { actor(ChmRemoveAllWithHashTest::compute, 4, 2) }
                }
                post { actor(ChmRemoveAllWithHashTest::get, 4) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ChmRemoveAllWithHashTest::removeAllWithHash, 4) }
                    thread { actor(ChmRemoveAllWithHashTest::compute, 4, 2) }
                }
                post { actor(ChmRemoveAllWithHashTest::get, 4) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

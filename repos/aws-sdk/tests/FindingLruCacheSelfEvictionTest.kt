// aws-sdk-java-v2 utils 2.60.1 — LruCache of capacity 1: a get() evicts the entry it has just inserted while another
// thread's entry sits in the map but not yet in the LRU list; the next get() of the same key misses again.
// get(2) inserts its entry with computeIfAbsent (LruCache.java:71) and has not reached `synchronized (listLock)`
// (line 73) yet. get(3) links its own entry, finds `size() > maxCacheSize` (line 161: the map holds 2 and 3) and
// evicts the least recently used entry of the list (lines 170-180), which is its own entry, the only one linked.
//
// Every sequential order of get(2) || get(3); get(3), followed by get(2), gives one of
//   2#1 | 3#1, 3#1 | 2#2      (get(2) first)
//   2#1 | 3#1, 3#2 | 2#2      (get(2) between the two get(3))
//   2#1 | 3#1, 3#1 | 2#1      (get(2) last)
// The self-eviction gives 2#1 | 3#1, 3#2 | 2#1: the second get(3) misses, yet 2 stays cached.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLruCacheSelfEvictionTest {
    private val cache = CountingLruCache(1).cache

    @Operation fun get(k: Int): String = cache.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLruCacheSelfEvictionTest::get, 2) }
                    thread {
                        actor(FindingLruCacheSelfEvictionTest::get, 3)
                        actor(FindingLruCacheSelfEvictionTest::get, 3)
                    }
                }
                post { actor(FindingLruCacheSelfEvictionTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AwsWarmUp.ensure() }
    }
}

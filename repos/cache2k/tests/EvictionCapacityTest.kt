// cache2k 2.6.1.Final — eviction (ClockProPlusEviction behind HeapCache) of a cache with entryCapacity(1).
// Cache2kBuilder.entryCapacity: "The maximum number of entries hold by the cache. When the maximum size is reached,
// by inserting new entries, the cache eviction algorithm will remove one or more entries to keep the size within
// the configured limit."
// Suspicion from the source (AbstractEviction.isEvictionNeeded): an insert that finds another insert's eviction
// running counts that eviction as room for itself, although the other insert needs the room for its own entry.
package org.cache2k.core

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class EvictionCapacityTest {
    private val cache = Cache2kSupport.cache(1)

    @Operation fun put(k: Int) = cache.put(k, k)

    /** The keys present in the cache once every thread has finished. */
    @Operation fun present(): List<Int> = listOf(2, 3, 4).filter { cache.containsKey(it) }

    // One entry in a cache of capacity 1; two threads insert one new key each. In every sequential order the second
    // put evicts the first one's entry, so exactly one key is present at the end.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(EvictionCapacityTest::put, 2) }
                parallel {
                    thread { actor(EvictionCapacityTest::put, 3) }
                    thread { actor(EvictionCapacityTest::put, 4) }
                }
                post { actor(EvictionCapacityTest::present) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Cache2kWarmUp.ensure() } }
}

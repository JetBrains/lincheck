// cache2k 2.6.1.Final — two concurrent puts of new keys into an empty cache with entryCapacity(1) both complete, and
// afterwards the cache holds two entries.
// Cache2kBuilder.entryCapacity: "The maximum number of entries hold by the cache. When the maximum size is reached,
// by inserting new entries, the cache eviction algorithm will remove one or more entries to keep the size within
// the configured limit."
// HeapCache.insertNewEntry asks the eviction whether room is needed (evictEventuallyBeforeInsertOnSegment) before it
// inserts the entry, and ignores the answer of the later submitWithoutTriggeringEviction: two inserts that check
// before either has inserted both see room for one entry.
package org.cache2k.core

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingEvictionCapacityExceededTest {
    private val cache = Cache2kSupport.cache(1)

    @Operation fun put(k: Int) = cache.put(k, k)

    /**
     * The number of the two keys present once both puts have finished
     * (no Kotlin collection helpers: classes the checker sees for the first time are instrumented during the run).
     */
    @Operation fun present(): Int = (if (cache.containsKey(3)) 1 else 0) + (if (cache.containsKey(4)) 1 else 0)

    // In every sequential order the second put evicts the first one's entry: present() must return 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(FindingEvictionCapacityExceededTest::put, 3) }
                    thread { actor(FindingEvictionCapacityExceededTest::put, 4) }
                }
                post { actor(FindingEvictionCapacityExceededTest::present) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Cache2kWarmUp.ensure() } }
}

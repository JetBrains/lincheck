// cache2k 2.6.1.Final — HeapCache (IntHeapCache for Integer keys) built by Cache2kBuilder, checked for
// linearizability under sequential consistency and under the relaxed Java memory model.
// Cache Javadoc: "the cache allows concurrent access and modification to its content"; putIfAbsent and
// computeIfAbsent are "performed atomically". The capacity (100) is never reached, so no eviction takes place.
// Lookups go through StampedHash's optimistic read and return a found entry without validation; the reader then
// reads the entry's volatile nextRefreshTime and valueOrException. Mutations lock the entry (synchronized) and
// re-check isGone(); computeIfAbsent marks the entry as processing and other mutators wait() for it.
// The first version (random scenarios and a rehash scenario, logs in out/logs/first-version/) did not finish its
// first scenario under sc and jmm, nor its first random scenario under classic, in 120 s: this version runs four
// small custom scenarios without a rehash (the rehash is covered by StampedHashTest).
package org.cache2k.core

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Keys 130 and 194 share lock segment 2 and table slot 2, so they form one collision chain. */
class HeapCacheTest {
    private val cache = Cache2kSupport.cache(100)

    private fun keyOf(i: Int) = 130 + 64 * i

    @Operation fun put(k: Int, v: Int) = cache.put(keyOf(k), v)
    @Operation fun peek(k: Int): Int? = cache.peek(keyOf(k))
    @Operation fun putIfAbsent(k: Int, v: Int): Boolean = cache.putIfAbsent(keyOf(k), v)
    @Operation fun computeIfAbsent(k: Int, v: Int): Int = cache.computeIfAbsent(keyOf(k), ConstantFunction(v))
    @Operation fun containsAndRemove(k: Int): Boolean = cache.containsAndRemove(keyOf(k))

    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 1000 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 250
            // A new entry is published through the plain table slot while the other thread looks it up.
            addCustomScenario {
                parallel {
                    thread { actor(HeapCacheTest::put, 0, 2) }
                    thread { actor(HeapCacheTest::peek, 0) }
                }
            }
            // A new chain head (its `another` link written just before) in front of an entry another thread reads.
            addCustomScenario {
                initial { actor(HeapCacheTest::put, 0, 2) }
                parallel {
                    thread { actor(HeapCacheTest::put, 1, 3) }
                    thread {
                        actor(HeapCacheTest::peek, 0)
                        actor(HeapCacheTest::peek, 1)
                    }
                }
            }
            // Remove and re-insert while another thread reads twice: the second read may not go back in time.
            addCustomScenario {
                initial { actor(HeapCacheTest::put, 0, 2) }
                parallel {
                    thread {
                        actor(HeapCacheTest::containsAndRemove, 0)
                        actor(HeapCacheTest::put, 0, 3)
                    }
                    thread {
                        actor(HeapCacheTest::peek, 0)
                        actor(HeapCacheTest::peek, 0)
                    }
                }
            }
            // computeIfAbsent holds the entry in the COMPUTE processing state; putIfAbsent waits for it.
            addCustomScenario {
                parallel {
                    thread { actor(HeapCacheTest::computeIfAbsent, 0, 2) }
                    thread {
                        actor(HeapCacheTest::putIfAbsent, 0, 3)
                        actor(HeapCacheTest::peek, 0)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Cache2kWarmUp.ensure() } }
}

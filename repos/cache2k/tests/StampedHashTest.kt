// cache2k 2.6.1.Final — StampedHash, HeapCache's own hash table, used the way HeapCache uses it
// (insertNewEntry, lookupEntry, removeEntryForEviction).
// Lookups are optimistic: StampedLock.tryOptimisticRead, then plain reads of the `entries` field, of a slot and of the
// `another` links of the collision chain; a found entry is returned without validation, a miss only after
// StampedLock.validate succeeds (otherwise the lookup is repeated under the read lock).
// Inserts and removals hold the segment write lock. The insert that overfills its segment rehashes the whole table
// under all segment locks, relinking the `another` fields of the existing entries in place.
package org.cache2k.core

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Keys 130, 194 and 258 share lock segment 2 and table slot 2 (hash & 63 == 2), so they form one collision chain.
 * With 8 CPUs there are 16 segments and a segment holds at most 2 entries before the table is doubled:
 * the third insert rehashes (the warm-up prints the limit).
 */
@Param(name = "key", gen = IntGen::class, conf = "0:2")
class StampedHashTest {
    private val hash = StampedHash<Int, Int>(null)

    private fun keyOf(i: Int) = 130 + 64 * i

    /** HeapCache.insertNewEntry: insert under the segment write lock, then checkExpand without a lock. */
    @Operation fun insert(@Param(name = "key") i: Int): Boolean {
        val k = keyOf(i)
        val e = Entry<Int, Int>(k, k)
        val l = hash.getSegmentLock(k)
        val stamp = l.writeLock()
        val inserted = try { hash.insertWithinLock(e, k, k) === e } finally { l.unlockWrite(stamp) }
        hash.checkExpand(k)
        return inserted
    }

    @Operation fun contains(@Param(name = "key") i: Int): Boolean {
        val k = keyOf(i)
        return hash.lookup(k, k, k) != null
    }

    /** Look the entry up, then remove it under the segment write lock (as eviction does). */
    @Operation fun remove(@Param(name = "key") i: Int): Boolean {
        val k = keyOf(i)
        val e = hash.lookup(k, k, k) ?: return false
        return hash.remove(e)
    }

    private fun options() = LincheckSettings {
        // The rehash scans all 64 slots and lockAll() takes 16 locks: the default loop bound (50) reports such
        // bounded loops as a livelock.
        modelChecking { loopDetection { loopBound = 1000 } }
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
            // The third insert into the segment rehashes while the other thread looks up the two present keys.
            addCustomScenario {
                initial {
                    actor(StampedHashTest::insert, 0)
                    actor(StampedHashTest::insert, 1)
                }
                parallel {
                    thread { actor(StampedHashTest::insert, 2) }
                    thread {
                        actor(StampedHashTest::contains, 0)
                        actor(StampedHashTest::contains, 1)
                    }
                }
            }
            // A new chain head is published while the other thread looks up the entry behind it.
            addCustomScenario {
                initial { actor(StampedHashTest::insert, 0) }
                parallel {
                    thread { actor(StampedHashTest::insert, 1) }
                    thread { actor(StampedHashTest::contains, 0) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { Cache2kWarmUp.ensure() } }
}

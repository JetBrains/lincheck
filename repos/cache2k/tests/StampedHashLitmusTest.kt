// cache2k 2.6.1.Final — StampedHash optimistic lookups as litmus programs, explored exhaustively (if the budget
// allows) under the relaxed model, to complement the bounded runs of StampedHashTest.
// insertWithinLock writes `e.another = tab[idx]` and then `tab[idx] = e` with plain stores under the segment write
// lock (StampedLock.writeLock: CAS, then Unsafe.storeStoreFence); lookup reads the slot and the `another` links with
// plain loads after tryOptimisticRead (volatile load) and, on a miss, calls validate (Unsafe.loadFence, volatile load).
// The rehash shape cannot run here: explore() uses the default loop bound (50), and the rehash scans 64 slots.
package org.cache2k.core

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** HeapCache.insertNewEntry without the eviction: insert under the segment write lock, then checkExpand. */
private fun insertKey(hash: StampedHash<Int, Int>, k: Int): Boolean {
    val e = Entry<Int, Int>(k, k)
    val l = hash.getSegmentLock(k)
    val stamp = l.writeLock()
    val inserted = try { hash.insertWithinLock(e, k, k) === e } finally { l.unlockWrite(stamp) }
    hash.checkExpand(k)
    return inserted
}

private fun containsKey(hash: StampedHash<Int, Int>, k: Int): Boolean = hash.lookup(k, k, k) != null

class StampedHashLitmusTest {
    /**
     * Key 130 is present; the writer inserts 194 into the same slot, in front of it. The reader looks up 130:
     * if it reads the new head but a stale (null) `another` link, validate must fail and send it to the read lock.
     * Every outcome must be `true`.
     */
    private fun headInsert(model: Model) = explore(model, invocations = 20_000) {
        val hash = StampedHash<Int, Int>(null)
        insertKey(hash, 130)
        var found = false
        val writer = thread { insertKey(hash, 194) }
        val reader = thread { found = containsKey(hash, 130) }
        writer.join(); reader.join()
        found
    }

    /**
     * The table is empty; the writer inserts 130 while the reader looks it up. Both answers are linearizable;
     * a reader that finds the entry reads its final fields (hashCode, key) without validation and must not throw.
     */
    private fun firstInsert(model: Model) = explore(model, invocations = 20_000) {
        val hash = StampedHash<Int, Int>(null)
        var found = false
        val writer = thread { insertKey(hash, 130) }
        val reader = thread { found = containsKey(hash, 130) }
        writer.join(); reader.join()
        found
    }

    private fun check(model: Model) {
        val a = headInsert(model)
        println("headInsert $model: $a")
        val b = firstInsert(model)
        println("firstInsert $model: $b")
        check(a.failure == null && a.exceptions.isEmpty() && false !in a.distinctValues) { "headInsert failed" }
        check(b.failure == null && b.exceptions.isEmpty()) { "firstInsert failed" }
        check(a.exhausted && b.exhausted) { "not exhausted" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)

    companion object { init { Cache2kWarmUp.ensure() } }
}

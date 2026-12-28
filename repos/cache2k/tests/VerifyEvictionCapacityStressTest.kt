// Verifier's check of F1 on real threads, without Lincheck.
// A cache2k cache with entryCapacity(c); in each round T threads put one new key each at the same time (released by a
// barrier). When all puts have returned and no thread touches the cache, the test counts the entries.
// The histogram shows whether the count stays above the capacity while the cache is idle, and by how much.
package org.cache2k.core

import org.junit.Test
import java.util.TreeMap
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread

class VerifyEvictionCapacityStressTest {
    private fun rounds(threads: Int, rounds: Int, capacity: Long): Map<Int, Int> {
        val cache = Cache2kSupport.cache(capacity)
        val start = CyclicBarrier(threads + 1)
        val done = CyclicBarrier(threads + 1)
        val histogram = TreeMap<Int, Int>()
        val workers = (0 until threads).map { t ->
            thread(isDaemon = true) {
                for (r in 0 until rounds) {
                    start.await()
                    cache.put(2 + r * threads + t, t)
                    done.await()
                }
            }
        }
        for (r in 0 until rounds) {
            start.await()
            done.await()
            histogram.merge(cache.keys().count(), 1, Int::plus)
        }
        workers.forEach { it.join() }
        cache.close()
        return histogram
    }

    @Test fun stress() {
        var above = false
        for ((threads, capacity) in listOf(2 to 1L, 4 to 1L, 8 to 1L, 4 to 10L)) {
            val histogram = rounds(threads, 20_000, capacity)
            println("threads=$threads capacity=$capacity rounds=20000 entries after each round: $histogram")
            if (histogram.keys.max() > capacity) above = true
        }
        check(!above) { "the entry count stayed above entryCapacity after a round" }
    }
}

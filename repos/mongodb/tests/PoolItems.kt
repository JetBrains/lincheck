// Shared by the ConcurrentPool tests: pooled items and an ItemFactory that records what the pool does with them.
// All bookkeeping uses atomics, so the harness adds no data races of its own.
package com.mongodb.internal.connection

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

/** A pooled item; `closes` counts the ItemFactory.close calls, `handOuts` the times a test took it from the pool. */
class PoolItem(val id: Int) {
    val closes = AtomicInteger()
    val handOuts = AtomicInteger()
}

/**
 * ItemFactory for ConcurrentPool: numbers the items it creates (at most [capacity]), counts closes,
 * and lets prune() close every idle item.
 */
class PoolItems(private val capacity: Int = 8) : ConcurrentPool.ItemFactory<PoolItem> {
    private val nextId = AtomicInteger()
    private val items = AtomicReferenceArray<PoolItem>(capacity)

    override fun create(): PoolItem {
        val id = nextId.getAndIncrement()
        check(id < capacity) { "more items than the test expects" }
        val item = PoolItem(id)
        items.set(id, item)
        return item
    }

    override fun close(t: PoolItem) {
        t.closes.incrementAndGet()
    }

    override fun shouldPrune(t: PoolItem): Boolean = true

    /** Items created so far that were never closed. */
    fun openCount(): Int {
        var open = 0
        for (i in 0 until nextId.get()) if (items.get(i).closes.get() == 0) open++
        return open
    }
}

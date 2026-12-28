// Shared helpers of the ConcurrentLinkedHashMap 1.4.2 tests.
// The tests live in the library's package because they reach the package-private ConcurrentHashMapV8
// (the bundled backport of JDK 8's ConcurrentHashMap that backs every ConcurrentLinkedHashMap):
// its thread-local counter hash (pinThreadHash) and, in ConcurrentHashMapV8Test, the class itself.
package com.googlecode.concurrentlinkedhashmap

/** A map bounded to [capacity] entries (default weigher: every entry weighs 1). */
internal fun clhm(capacity: Long): ConcurrentLinkedHashMap<Int, Int> =
    ConcurrentLinkedHashMap.Builder<Int, Int>().maximumWeightedCapacity(capacity).build()

/**
 * Gives the current thread a fresh, fixed counter hash for ConcurrentHashMapV8's size counter.
 *
 * ConcurrentHashMapV8.addCount falls back to fullAddCount when its CAS of baseCount fails, which reads the
 * per-thread CounterHashCode from a static ThreadLocal and, if there is none, draws one from the static
 * AtomicInteger counterHashCodeGenerator. Both outlive one explored execution (the checker's worker threads
 * are reused, the static atomic was created before the run), so the event-structure checker would see objects
 * it has not registered and values that change between replays. Setting a new object with a constant code at
 * the start of every operation that can change the size makes the counter path deterministic; it only picks
 * the counter cell and does not change what the map does.
 */
internal fun pinThreadHash() {
    val hc = ConcurrentHashMapV8.CounterHashCode()
    hc.code = 0x61c88647
    ConcurrentHashMapV8.threadCounterHashCode.set(hc)
}

/** Initializes the hash table of a fresh map, so that the parallel part never races on the lazy initTable(). */
internal fun initTable(map: MutableMap<Int, Int>) {
    pinThreadHash()
    map[9] = 9
    map.remove(9)
}

/**
 * Loads and initializes the library classes on the plain JVM before the model checker starts
 * (class initializers with static state are not part of what is tested).
 */
object ClhmWarmUp {
    init {
        pinThreadHash()
        val m = clhm(2)
        m.put(2, 5); m.put(2, 6); m.putIfAbsent(3, 7); m.replace(3, 5); m.replace(3, 5, 6)
        m.get(2); m.getQuietly(2); m.containsKey(3); m.put(4, 5)
        m.remove(2, 6); m.remove(3); m.remove(4); m.setCapacity(1); m.size; m.weightedSize()
        val c = ConcurrentHashMapV8<Int, Int>()
        c.put(2, 5); c.put(2, 6); c.putIfAbsent(3, 7); c.replace(3, 5); c.replace(3, 5, 6)
        c.get(2); c.containsKey(3); c.remove(2, 6); c.remove(3); c.size
        ConcurrentHashMapV8.CounterCell(0L)
        ConcurrentHashMapV8.threadCounterHashCode.remove()
    }

    fun ensure() {}
}

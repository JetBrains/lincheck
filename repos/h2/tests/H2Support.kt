// Shared helpers of the H2 tests.
import org.h2.mvstore.MVMap
import org.h2.mvstore.MVStore
import org.h2.mvstore.cache.CacheLongKeyLIRS
import org.h2.mvstore.type.IntegerDataType

/**
 * A `CacheLongKeyLIRS` with a single segment, so that all keys share one segment (one lock, one hash table).
 * Every entry is accounted as `sizeOf(value) + Entry.TOTAL_MEMORY_OVERHEAD` = 16 + 112 = 128 units,
 * so `maxMemory = 256` holds two resident entries and the third put evicts the oldest one.
 */
fun lirsCache(maxMemory: Long): CacheLongKeyLIRS<Int> {
    val config = CacheLongKeyLIRS.Config()
    config.maxMemory = maxMemory
    config.segmentCount = 1
    return CacheLongKeyLIRS(config)
}

/** An in-memory MVStore (no file name: no file store, no background writer thread) and one Integer map. */
fun inMemoryMap(): MVMap<Int, Int> {
    val store = MVStore.Builder().open()
    return store.openMap("m", MVMap.Builder<Int, Int>().keyType(IntegerDataType.INSTANCE).valueType(IntegerDataType.INSTANCE))
}

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts
 * (static singletons such as `IntegerDataType.INSTANCE`, the `DecisionMaker` constants, `MVMap.CPU_COUNT`).
 */
object H2WarmUp {
    init {
        val cache = lirsCache(256)
        for (k in 2L..5L) cache.put(k, k.toInt())
        cache.get(2L); cache.peek(3L); cache.getMemory(4L); cache.containsKey(5L); cache.remove(4L)
        val big = lirsCache(1L shl 20)
        for (k in 2L..12L) big.put(k, k.toInt())
        big.remove(2L)
        val map = inMemoryMap()
        map.put(2, 2); map.get(2); map.putIfAbsent(3, 3); map.replace(3, 4); map.remove(2); map.remove(3)
    }

    fun ensure() {}
}

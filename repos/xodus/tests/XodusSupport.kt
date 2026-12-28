// Shared helpers of the Xodus tests.
import jetbrains.exodus.core.dataStructures.NonAdjustableConcurrentObjectCache
import jetbrains.exodus.core.dataStructures.persistent.PersistentBitTreeLongSet
import jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap
import jetbrains.exodus.core.dataStructures.persistent.PersistentObjectCache
import jetbrains.exodus.core.dataStructures.persistent.read
import jetbrains.exodus.core.dataStructures.persistent.write
import jetbrains.exodus.core.dataStructures.persistent.writeFinally
import jetbrains.exodus.core.execution.SharedTimer

/**
 * `PersistentObjectCache` without the hit-rate adjuster. Every `CacheHitRateable` registers a periodic task with the
 * global `SharedTimer` thread in its constructor unless `getCacheAdjuster()` returns null; the library's own
 * `NonAdjustable*Cache` classes (NonAdjustableCaches.kt) do exactly this for the array caches.
 */
class NonAdjustablePersistentObjectCache<K, V>(size: Int) : PersistentObjectCache<K, V>(size) {
    override fun getCacheAdjuster(): SharedTimer.ExpirablePeriodicTask? = null
}

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts
 * (static `EMPTY_ROOT` of the hash trie, the slf4j logger of `PersistentLinkedHashMap`, lambda call sites).
 */
object XodusWarmUp {
    init {
        val set = PersistentBitTreeLongSet()
        set.write { add(1); add(2); remove(1) }
        set.read { size(); contains(1) }
        val map = PersistentHashMap<Int, Int>()
        map.writeFinally { put(1, 1); put(2, 2) }
        map.writeFinally { removeKey(1) }
        map.current.get(2)
        val cache = NonAdjustableConcurrentObjectCache<Int, Int>(16, 2)
        cache.cacheObject(1, 1); cache.getObject(1); cache.getObject(2)
        val poc = NonAdjustablePersistentObjectCache<Int, Int>(16)
        poc.put(1, 1); poc.put(2, 2); poc.get(1); poc.get(3); poc.remove(2); poc.getObject(1)
    }

    fun ensure() {}
}

// Shared helpers of the Ehcache 3.12.0 tests.
import org.ehcache.UserManagedCache
import org.ehcache.config.builders.ResourcePoolsBuilder
import org.ehcache.config.builders.UserManagedCacheBuilder
import org.ehcache.core.spi.time.TimeSource
import org.ehcache.impl.internal.TimeSourceConfiguration
import org.ehcache.core.events.NullStoreEventDispatcher
import org.ehcache.core.store.StoreConfigurationImpl
import org.ehcache.expiry.ExpiryPolicy
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.ehcache.impl.internal.sizeof.NoopSizeOfEngine
import org.ehcache.impl.internal.store.heap.OnHeapStore
import java.util.function.Consumer

/** A clock that never moves: no entry expires and the access-time updates take no branch that depends on time. */
class FixedTimeSource : TimeSource {
    override fun getTimeMillis(): Long = 1000L
}

/**
 * A heap-only user-managed cache of 100 entries with the default expiry (none) and a fixed clock.
 * The tests use at most three keys, so the capacity is never reached and nothing is evicted.
 */
fun heapCache(init: Boolean): UserManagedCache<Int, Int> =
    UserManagedCacheBuilder.newUserManagedCacheBuilder(Int::class.javaObjectType, Int::class.javaObjectType)
        .withResourcePools(ResourcePoolsBuilder.heap(100))
        .using(TimeSourceConfiguration(FixedTimeSource()))
        .build(init)

/**
 * An OnHeapStore of 100 entries built the way OnHeapStore.Provider.createCachingTier builds one
 * (OnHeapStore.java:1648-1659, 1697-1698), minus the provider's weak registry and the statistics:
 * no StatisticsService (BaseStore then uses ZeroOperationStatistic), no expiry, a fixed clock, no size-of engine,
 * no event listeners.
 */
fun heapStore(): OnHeapStore<Int, Int> {
    val config = StoreConfigurationImpl<Int, Int>(
        Int::class.javaObjectType, Int::class.javaObjectType, null, FixedTimeSource::class.java.classLoader,
        ExpiryPolicy.NO_EXPIRY, ResourcePoolsBuilder.heap(100).build(), 1, null, null)
    return OnHeapStore(config, FixedTimeSource(), NoopSizeOfEngine(), NullStoreEventDispatcher.nullStoreEventDispatcher(), null)
}

/** The callback of Store.putIfAbsent; a fresh instance per call, so that it is created inside the checked execution. */
class IgnoreBoolean : Consumer<Boolean> {
    override fun accept(t: Boolean) {}
}

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts:
 * the builder resolves its services through ServiceLoader and reflection, which is not what is tested.
 */
object EhcacheWarmUp {
    init {
        val cache = heapCache(true)
        cache.put(2, 1); cache.put(2, 2); cache.putIfAbsent(3, 1); cache.replace(3, 2); cache.replace(3, 2, 3)
        cache.get(2); cache.get(4); cache.containsKey(2); cache.remove(2, 2); cache.remove(3)
        cache.status
        cache.close()
        val store = heapStore()
        store.put(2, 1); store.put(2, 2); store.putIfAbsent(3, 1, IgnoreBoolean()); store.replace(3, 2); store.replace(3, 2, 3)
        store.get(2); store.get(4); store.containsKey(2); store.remove(2, 2); store.remove(3)
        val map = ConcurrentHashMap<Int, Int>(1)
        for (k in 2..20) map.put(k, k)
        map.get(2); map.putIfAbsent(2, 1); map.replace(2, 3); map.replace(2, 3, 4); map.remove(2, 4)
        map.compute(21) { _, old -> if (old == null) 1 else null }
        map.removeAllWithHash(3.hashCode())
        map.remove(4)
        map.size
    }

    fun ensure() {}
}

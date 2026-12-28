// Shared helpers of the Caffeine tests.
import com.github.benmanes.caffeine.cache.Caffeine
import java.util.concurrent.Executor
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.TimeUnit

/**
 * Runs maintenance and listener tasks in the calling thread ("A test may instead prefer to configure the
 * cache to execute tasks directly on the same thread", Caffeine.executor), so that the test controls
 * every thread that touches the cache.
 */
val sameThread = Executor { it.run() }

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts:
 * LocalCacheFactory resolves the generated cache class reflectively (findClass, static VarHandle) and
 * caches the factory in a static map, which is class-loading work and not part of what is tested.
 */
object CaffeineWarmUp {
    init {
        ForkJoinPool.commonPool()
        val clock = ManualTicker()
        val caches = listOf(
            Caffeine.newBuilder().maximumSize(100).executor(sameThread).build<Int, Int>(),
            Caffeine.newBuilder().expireAfterWrite(10, TimeUnit.NANOSECONDS).ticker(clock)
                .executor(sameThread).build<Int, Int>(),
        )
        for (cache in caches) {
            val map = cache.asMap()
            map.put(1, 1); map.put(1, 2); map.putIfAbsent(2, 1); map.replace(2, 3)
            cache.getIfPresent(1); cache.getIfPresent(3)
            clock.advance(20)
            cache.getIfPresent(1); map.put(1, 3); map.remove(1); map.remove(2)
            cache.cleanUp()
        }
    }

    fun ensure() {}
}

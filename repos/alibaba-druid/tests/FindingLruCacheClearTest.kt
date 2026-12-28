// druid 1.2.28 — com.alibaba.druid.util.ConcurrentLruCache.clear() (ConcurrentLruCache.java:129-142) first unlinks
// the entries of the eviction queue and only then runs the pending write tasks (writeOperations.drainAll(),
// line 138). A put that has already returned, but whose AddTask is still pending because its tryLock (line 109) lost
// to another thread's drain, is linked into the eviction queue by that trailing drainAll: the entry stays in the
// cache after clear() returns, although the put completed before clear() started.
// Spring fixed this in its copy (commit bb7ea37f1b, "Drain pending writes before evicting in
// ConcurrentLruCache.clear()", gh-37287). druid calls clear() from WallProvider.clearCache/clearWhiteList
// (WallProvider.java:338-346), behind WallFilter.clearProviderCache and the WallFilterMBean.clearWhiteList operation.
import com.alibaba.druid.util.ConcurrentLruCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Function

class FindingLruCacheClearTest {
    // Capacity 4: nothing is ever evicted in this scenario.
    private val cache = ConcurrentLruCache<Int, Int>(4)
    private val generator = Function<Int, Int> { k -> k * 10 }

    @Operation fun put(k: Int): Int = cache.computeIfAbsent(k, generator)
    @Operation fun clear() = cache.clear()
    @Operation fun get(k: Int): Int? = cache.get(k)

    // Thread 2 puts key 2 and then clears the cache, while thread 1 puts key 3 (and drains the write tasks).
    // put(2) happens before clear() in thread 2, so get(2) afterwards is null in every sequential order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLruCacheClearTest::put, 3) }
                    thread {
                        actor(FindingLruCacheClearTest::put, 2)
                        actor(FindingLruCacheClearTest::clear)
                    }
                }
                post { actor(FindingLruCacheClearTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

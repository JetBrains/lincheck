// druid 1.2.28 — com.alibaba.druid.util.ConcurrentLruCache, a copy of Spring's ConcurrentLruCache (class Javadoc,
// ConcurrentLruCache.java:15-20): "Simple LRU (Least Recently Used) cache, bounded by a specified cache capacity."
//
// markAsRemoved() (ConcurrentLruCache.java:147-156) decrements currentSize without checking whether the node is
// already REMOVED. When an eviction (AddTask.evictEntries, lines 221-230) polls a node that a concurrent remove(K)
// has taken out of the map but whose RemovalTask has not run yet, the eviction decrements the size and the
// RemovalTask (lines 243-247) decrements it again. currentSize then stays one below the number of entries, and the
// cache keeps one entry more than its capacity for good. Spring fixed this in its copy (commit c1aa1b7405,
// "Prevent double size decrement in ConcurrentLruCache", 2026-09-14).
import com.alibaba.druid.util.ConcurrentLruCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Function

class FindingLruCacheDoubleDecrementTest {
    private val cache = ConcurrentLruCache<Int, Int>(1)
    private val generator = Function<Int, Int> { k -> k * 10 }

    @Operation fun put(k: Int): Int = cache.computeIfAbsent(k, generator)
    @Operation fun remove(k: Int): Boolean = cache.remove(k)
    @Operation fun get(k: Int): Int? = cache.get(k)
    @Operation fun size(): Int = cache.size()

    // Capacity 1 holding key 2; remove(2) races with put(3), whose eviction removes key 2.
    // Sequentially, put(4) then evicts key 3: get(3) = null and size() = 1 in every order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            addCustomScenario {
                initial { actor(FindingLruCacheDoubleDecrementTest::put, 2) }
                parallel {
                    thread { actor(FindingLruCacheDoubleDecrementTest::remove, 2) }
                    thread { actor(FindingLruCacheDoubleDecrementTest::put, 3) }
                }
                post {
                    actor(FindingLruCacheDoubleDecrementTest::put, 4)
                    actor(FindingLruCacheDoubleDecrementTest::get, 3)
                    actor(FindingLruCacheDoubleDecrementTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

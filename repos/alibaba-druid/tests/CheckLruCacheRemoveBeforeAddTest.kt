// Verifier's check, not an agent candidate: does druid's ConcurrentLruCache copy also carry the path of the second run's
// Spring finding F70 (repos/spring/tests/FindingLruOvershootTest.kt)? A put inserts its node into the map
// (ConcurrentLruCache.java:69-79) and is preempted before processWrite(new AddTask(node)) (line 82); remove() of the same
// key drains its RemovalTask first, whose markAsRemoved (line 152) counts down a node that was never counted; put(3) then
// counts up without evicting, and the late AddTask counts up again but skips the eviction (line 215: the node is no
// longer active). The F2 path (an eviction and a RemovalTask both counting down one node) is a different one.
// Same scenario as Spring's test, with computeIfAbsent for Spring's get. Capacity 1: the quiescent size() must be 1.
import com.alibaba.druid.util.ConcurrentLruCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Function

class CheckLruCacheRemoveBeforeAddTest {
    private val cache = ConcurrentLruCache<Int, Int>(1)
    private val generator = Function<Int, Int> { k -> k * 10 }

    @Operation fun put(k: Int): Int = cache.computeIfAbsent(k, generator)
    @Operation fun remove(k: Int): Boolean = cache.remove(k)
    @Operation fun size(): Int = cache.size()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(CheckLruCacheRemoveBeforeAddTest::put, 1) }
                parallel {
                    thread { actor(CheckLruCacheRemoveBeforeAddTest::put, 2) }
                    thread {
                        actor(CheckLruCacheRemoveBeforeAddTest::remove, 2)
                        actor(CheckLruCacheRemoveBeforeAddTest::put, 3)
                    }
                }
                post {
                    actor(CheckLruCacheRemoveBeforeAddTest::put, 3)
                    actor(CheckLruCacheRemoveBeforeAddTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

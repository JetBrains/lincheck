// Caffeine 3.3.1 — BoundedLocalCache with expireAfterWrite and a manual ticker.
// An entry lives for 10 ticks; advance() moves the clock by 20, which expires everything written before it.
// A reader decides "expired or not" from the entry's write time and then reads the value without a lock
// (BoundedLocalCache.getIfPresent), while a writer that revives an expired entry stores the value and then
// the write time (BoundedLocalCache.put): the reader must never combine the new time with the old value.
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The manual clock. A named class and not a lambda: the checker cannot see an object that is reachable
 * only through a variable captured by a lambda (NullPointerException in getAtomicAccessMemoryLocation).
 */
class ManualTicker : Ticker {
    private val nanos = AtomicLong()
    override fun read(): Long = nanos.get()
    fun advance(delta: Long) { nanos.addAndGet(delta) }
}

@Param(name = "key", gen = IntGen::class, conf = "1:1")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ExpireAfterWriteCacheTest {
    private val clock = ManualTicker()
    private val cache: Cache<Int, Int> = Caffeine.newBuilder()
        .expireAfterWrite(10, TimeUnit.NANOSECONDS)
        .ticker(clock)
        .executor(sameThread)
        .build()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = cache.asMap().put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = cache.getIfPresent(k)
    @Operation fun advance() = clock.advance(20)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }
        // An expired entry is overwritten while another thread reads it: the read sees nothing or the new value.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ExpireAfterWriteCacheTest::put, 1, 1)
                        actor(ExpireAfterWriteCacheTest::advance)
                    }
                    parallel {
                        thread { actor(ExpireAfterWriteCacheTest::put, 1, 2) }
                        thread { actor(ExpireAfterWriteCacheTest::get, 1) }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { CaffeineWarmUp.ensure() } }
}

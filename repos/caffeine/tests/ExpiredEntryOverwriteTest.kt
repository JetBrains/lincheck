// Caffeine 3.3.1 — BoundedLocalCache with expireAfterWrite: an expired entry is overwritten by put() while
// another thread reads it. The reader must see nothing (still expired) or the new value, never the old one.
// The writer stores the value (`VALUE.setRelease` + `VarHandle.storeStoreFence()`, PS.setValue) and then the
// write time (setOpaque); the reader loads the write time (getOpaque), calls `VarHandle.loadLoadFence()`
// (BoundedLocalCache.hasExpired) and then loads the value (getAcquire). The checker does not model these two
// fences (ToolGapStoreStoreFenceTest), so the jmm failure of this class is a tool gap.
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class ExpiredEntryOverwriteTest {
    private val clock = ManualTicker()
    private val cache: Cache<Int, Int> = Caffeine.newBuilder()
        .expireAfterWrite(10, TimeUnit.NANOSECONDS)
        .ticker(clock)
        .executor(sameThread)
        .build()

    @Operation fun put(k: Int, v: Int): Int? = cache.asMap().put(k, v)
    @Operation fun get(k: Int): Int? = cache.getIfPresent(k)
    @Operation fun advance() = clock.advance(20)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(ExpiredEntryOverwriteTest::put, 1, 1)
                    actor(ExpiredEntryOverwriteTest::advance)
                }
                parallel {
                    thread { actor(ExpiredEntryOverwriteTest::put, 1, 2) }
                    thread { actor(ExpiredEntryOverwriteTest::get, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { CaffeineWarmUp.ensure() } }
}

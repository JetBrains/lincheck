// aws-sdk-java-v2 utils 2.60.1 — CachedSupplier with the default OneCallerBlocks strategy and STRICT stale-value
// behaviour, driven by a manual clock. StaleValueBehavior.STRICT: "Strictly treat the stale time. Never return a stale
// cached value". A stale or empty cache makes every caller block on `refreshLock` (CachedSupplier.java:192-226) and
// re-check under the lock, so only one of them calls the supplier; `cachedValue` is volatile.
// The supplier returns the number of its calls, stale one clock step (10 s) after the clock's current time, and no
// prefetch time (prefetchTime(null): no prefetch and no jitter, CachedSupplier.java:302). advance() moves the clock by
// one step, so a value is stale after one advance. Prefetching is left out: OneCallerBlocks lets the other callers
// return the old value while one caller refreshes, which is documented and not linearizable.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.cache.CachedSupplier
import software.amazon.awssdk.utils.cache.RefreshResult
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/**
 * The refreshing supplier: the number of its calls, stale one clock step after the clock's current time, no prefetch.
 * A named class: the first version used a lambda capturing an AtomicInteger, and the experimental checker crashed
 * with a NullPointerException in getAtomicAccessMemoryLocation on it (out/logs/first-version/).
 */
class CountingRefresh(private val clock: ManualClock) : Supplier<RefreshResult<Int>> {
    private val calls = AtomicInteger()
    override fun get(): RefreshResult<Int> = RefreshResult.builder(calls.incrementAndGet())
        .staleTime(ManualClock.TIMES[clock.step + 1])
        .prefetchTime(null)
        .build()
}

class CachedSupplierTest {
    private val clock = ManualClock()
    private val supplier: CachedSupplier<Int> = CachedSupplier.builder(CountingRefresh(clock)).clock(clock).build()

    @Operation fun get(): Int = supplier.get()
    @Operation(nonParallelGroup = "clock") fun advance() {
        clock.step += 1
    }

    // Custom scenarios only: random scenarios of LruCacheTest (a lock and a ConcurrentHashMap) did not finish in 120 s.
    // The first and second versions (out/logs/first-version/, out/logs/second-version/) also moved the clock while the
    // other thread read (classic PASS); that scenario is left out here because a refresh racing with advance() takes
    // the STRICT fallback `now.plusSeconds(1)` (CachedSupplier.java:242), which allocates an Instant inside java.time
    // (see ManualClock).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            minimizeFailedScenario = false
            // Two callers on an empty cache: one refresh, both see 1.
            addCustomScenario {
                parallel {
                    thread { actor(CachedSupplierTest::get) }
                    thread { actor(CachedSupplierTest::get) }
                }
                post { actor(CachedSupplierTest::get) }
            }
            // Two callers on a stale cache: one refresh, both see 2.
            addCustomScenario {
                initial {
                    actor(CachedSupplierTest::get)
                    actor(CachedSupplierTest::advance)
                }
                parallel {
                    thread { actor(CachedSupplierTest::get) }
                    thread { actor(CachedSupplierTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AwsWarmUp.ensure() }
    }
}

// hutool 5.8.48 — SimpleCache.get(key, supplier) removes the key's lock from keyLockMap after unlocking it
// (SimpleCache.java:119-120) while another thread may still be queued on that lock. The queued thread later holds a
// lock that is no longer in the map, and the next caller creates a new lock for the same key (line 105): two threads
// pass the double check (line 109) at the same time and both call the supplier for one key.
// The supplier returns 1, 2, 3, ... so that every creation of a value is visible in the results.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class FindingSimpleCacheOrphanLockTest {
    private val created = AtomicInteger()
    private val cache = newSimpleCache()

    @Operation fun get(k: Int): Int {
        return cache.get(k, CountingSupplier(created))
    }
    @Operation fun remove(k: Int): Int? = cache.remove(k)

    // Thread 1 creates the value, removes it and asks for it again; thread 2 asks for it once.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingSimpleCacheOrphanLockTest::get, 2)
                        actor(FindingSimpleCacheOrphanLockTest::remove, 2)
                        actor(FindingSimpleCacheOrphanLockTest::get, 2)
                    }
                    thread { actor(FindingSimpleCacheOrphanLockTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

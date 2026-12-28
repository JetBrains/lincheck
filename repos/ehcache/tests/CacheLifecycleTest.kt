// Ehcache 3.12.0 — the life cycle of a user-managed cache: org.ehcache.core.StatusTransitioner (an AtomicReference
// to an InternalStatus.Transition; a thread that meets another thread's unfinished transition waits on it with
// wait/notifyAll) behind UserManagedCache.init/close/getStatus and the availability check of every cache operation.
// UserManagedCache Javadoc: init "@throws IllegalStateException if the UserManagedCache is not UNINITIALIZED",
// close "@throws IllegalStateException if the UserManagedCache is not AVAILABLE".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class CacheLifecycleTest {
    private val cache = heapCache(false)

    @Operation fun init(): String = try { cache.init(); "ok" } catch (e: IllegalStateException) { "ISE" }
    @Operation fun close(): String = try { cache.close(); "ok" } catch (e: IllegalStateException) { "ISE" }
    @Operation fun status(): String = cache.status.name
    @Operation fun get(k: Int): String = try { cache.get(k).toString() } catch (e: IllegalStateException) { "ISE" }
    @Operation fun put(k: Int, v: Int): String = try { cache.put(k, v); "ok" } catch (e: IllegalStateException) { "ISE" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // 1. Two threads initialise the cache: exactly one may succeed.
            addCustomScenario {
                parallel {
                    thread { actor(CacheLifecycleTest::init) }
                    thread { actor(CacheLifecycleTest::init) }
                }
                post { actor(CacheLifecycleTest::status) }
            }
            // 2. One thread initialises the cache while the other uses it.
            addCustomScenario {
                parallel {
                    thread { actor(CacheLifecycleTest::init) }
                    thread { actor(CacheLifecycleTest::put, 2, 1); actor(CacheLifecycleTest::status) }
                }
                post { actor(CacheLifecycleTest::get, 2) }
            }
            // 3. Two threads close an available cache: exactly one may succeed.
            addCustomScenario {
                initial { actor(CacheLifecycleTest::init) }
                parallel {
                    thread { actor(CacheLifecycleTest::close) }
                    thread { actor(CacheLifecycleTest::close) }
                }
                post { actor(CacheLifecycleTest::status) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

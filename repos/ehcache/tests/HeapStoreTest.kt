// Ehcache 3.12.0 — org.ehcache.impl.internal.store.heap.OnHeapStore, the heap tier, built directly (heapStore() in
// EhcacheSupport.kt) because a cache built with UserManagedCacheBuilder cannot be constructed under the
// event-structure checker (HeapCacheTest: IllegalAccessError in EhcacheBase.<init>, a tool gap).
// put/remove/putIfAbsent/replace go through the ConcurrentHashMap fork's compute/computeIfPresent (bin lock),
// get through its lock-free get. 100 entries, at most three keys: nothing is evicted; no expiry, fixed clock.
// Store.get Javadoc: returns null "if this store contains no mapping for the key or if it was evicted
// (or became expired) since it was initially installed".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class HeapStoreTest {
    private val store = heapStore()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): String = store.put(k, v).name
    @Operation fun get(@Param(name = "key") k: Int): Int? = store.get(k)?.get()
    @Operation fun remove(@Param(name = "key") k: Int): Boolean = store.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        store.putIfAbsent(k, v, IgnoreBoolean())?.get()
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = store.replace(k, v)?.get()
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): String = store.remove(k, v).name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 600
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

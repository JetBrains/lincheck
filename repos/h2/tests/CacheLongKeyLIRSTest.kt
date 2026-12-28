// h2 2.5.252 — CacheLongKeyLIRS ("multi-threading safe and supports concurrent access"): writes (put, remove and
// the stack moves of get) are synchronized per segment; find(), peek() and the entry fields are read without a lock.
// One segment with room for far more than the three keys 2..4, so nothing is evicted and no resize happens: the cache
// must behave like a map. (With eviction, the sequential specification returns the values that non-resident entries
// keep in WeakReferences, which the Javadoc does not promise; eviction and resize have their own Finding tests.)
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "2:4")
class CacheLongKeyLIRSTest {
    private val cache = lirsCache(1L shl 20)

    @Operation
    fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = cache.put(k.toLong(), v)

    @Operation
    fun get(@Param(name = "key") k: Int): Int? = cache.get(k.toLong())

    @Operation
    fun peek(@Param(name = "key") k: Int): Int? = cache.peek(k.toLong())

    @Operation
    fun remove(@Param(name = "key") k: Int): Int? = cache.remove(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

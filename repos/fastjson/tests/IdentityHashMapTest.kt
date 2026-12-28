// fastjson 1.2.84 — com.alibaba.fastjson.util.IdentityHashMap, "for concurrent IdentityHashMap" (class Javadoc,
// IdentityHashMap.java:20-24), the cache under ParserConfig.deserializers and SerializeConfig.serializers.
// put() links a new Entry into a plain bucket array without a lock; the code accepts lost entries:
// "并发是处理时会可能导致缓存丢失，但不影响正确性" (concurrent use may lose cache entries, but correctness is not
// affected; line 88). So the test checks only that promise: get() returns null or the value put for that key, never
// another value and never an exception. One bucket (table size 1), so every key collides; values are the key numbers.
import com.alibaba.fastjson.util.IdentityHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
class IdentityHashMapTest {
    private val map = IdentityHashMap<Any, Int>(1)
    private val k2 = Any()
    private val k3 = Any()
    private val k4 = Any()

    private fun key(k: Int): Any = when (k) {
        2 -> k2
        3 -> k3
        else -> k4
    }

    /** Caches value k under key k; the result (whether the key was there) depends on lost entries, so it is dropped. */
    @Operation
    fun put(@Param(name = "key") k: Int) {
        map.put(key(k), k)
    }

    /** True when get(k) is a miss or the value put for key k. */
    @Operation
    fun get(@Param(name = "key") k: Int): Boolean {
        val v = map.get(key(k))
        return v == null || v == k
    }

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

    companion object { init { Fj.ensure() } }
}

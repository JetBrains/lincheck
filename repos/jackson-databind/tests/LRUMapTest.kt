// jackson-databind 2.23.0 — LRUMap, the bounded "thread-safe" cache behind TypeFactory, DeserializerCache,
// SerializerCache and RootNameLookup, backed by util.internal.PrivateMaxEntriesMap (a ConcurrentLinkedHashMap fork).
// The capacity (100) is never reached, so no entry is ever evicted: put/putIfAbsent/get/clear must be linearizable.
// Keys start at 2 (a hash code of 1 becomes 0 under the checker).
import com.fasterxml.jackson.databind.util.LRUMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class LRUMapTest {
    private val map = LRUMap<Int, Int>(4, 100)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun clear() = map.clear()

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
}

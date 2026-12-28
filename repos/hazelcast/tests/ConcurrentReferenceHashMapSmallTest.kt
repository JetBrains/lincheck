// Hazelcast 5.7.0 — com.hazelcast.internal.util.ConcurrentReferenceHashMap, the operations and the map configuration
// of ConcurrentReferenceHashMapTest with a smaller budget: under sc and jmm that class timed out (150 s) in its
// second scenario (every put and remove takes the segment's ReentrantLock, which is slow to explore).
import com.hazelcast.internal.util.ConcurrentReferenceHashMap
import com.hazelcast.internal.util.ConcurrentReferenceHashMap.ReferenceType
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:5")
class ConcurrentReferenceHashMapSmallTest {
    private val map = ConcurrentReferenceHashMap<Int, Int>(1, 0.75f, 1, ReferenceType.STRONG, ReferenceType.STRONG, null)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 250
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 0
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

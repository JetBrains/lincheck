// Micronaut core 4.10.37 — io.micronaut.core.util.clhm.ConcurrentLinkedHashMap (a fork of
// ConcurrentLinkedHashMap 1.4.2 with an added computeIfAbsent), checked for linearizability of its
// ConcurrentMap operations under sequential consistency and under the relaxed Java memory model.
// The capacity (100) is never reached, so no eviction takes place: eviction is documented as best effort
// ("the maximum weighted capacity to coerce the map to and may exceed it temporarily").
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Keys from 2 upwards: the checker turns a hash code of 1 into 0 (GUIDE-RUN2 §6).
@Param(name = "key", gen = IntGen::class, conf = "2:3")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class ClhmMapTest {
    private val map = ConcurrentLinkedHashMap.Builder<Int, Int>().maximumWeightedCapacity(100).build()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map[k]
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun replaceIfEquals(@Param(name = "key") k: Int, @Param(name = "value") old: Int, @Param(name = "value") v: Int): Boolean =
        map.replace(k, old, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun computeIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        map.computeIfAbsent(k, ConstFn(v))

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

    companion object { init { MicronautWarmUp.ensure() } }
}

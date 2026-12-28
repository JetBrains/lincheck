// Micronaut core 4.10.37 — io.micronaut.core.util.CopyOnWriteMap ("Thread-safe map that is optimized for reads"):
// writers copy the HashMap under `synchronized` and publish it with VarHandle.setRelease, readers load it with
// getAcquire. Checked for linearizability under sequential consistency and under the relaxed Java memory model.
// maxSize 100 is never reached, so the random eviction (ThreadLocalRandom) never runs.
import io.micronaut.core.util.CopyOnWriteMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class CopyOnWriteMapTest {
    private val map = CopyOnWriteMap.create<Int, Int>(100)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map[k]
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun computeIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        map.computeIfAbsent(k, ConstFn(v))
    @Operation fun size(): Int = map.size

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

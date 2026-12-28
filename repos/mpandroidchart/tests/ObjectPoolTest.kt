// MPAndroidChart v4.0.1 (MPChartLib) — com.github.mikephil.charting.utils.ObjectPool, the pool behind the shared
// static pools of FSize, MPPointF, MPPointD and the viewport jobs: a plain Object[] stack with a plain pointer,
// guarded by @Synchronized get / recycle(obj) / recycle(list), plus a plain owner id in every instance that marks
// the instances stored in a pool. KDoc (ObjectPool.kt:10-11): "[create], [get] and [recycle] are synchronised; the
// capacity and count properties are read without a lock." poolCount / poolCapacity are therefore left out.
// Capacity 2, refill of half the capacity when empty, at most 3 kept instances: the random scenarios cross the
// refill, the resize and the drop paths, and recycling an instance that is already stored throws (documented).
import com.github.mikephil.charting.utils.ObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "idx", gen = IntGen::class, conf = "0:2")
class ObjectPoolTest {
    private val factory = ItemFactory()
    private val pool = ObjectPool.create(2, Item(-1, factory)).apply {
        replenishPercentage = 0.5f
        maxCapacity = 3
    }

    // Instances the pool did not create; recycling them is allowed (upstream ObjectPoolTest.poolStopsGrowingAtItsMaximum).
    private val spare = arrayOf(Item(100, factory), Item(101, factory), Item(102, factory))

    /** Takes an instance out of the pool and returns its id. */
    @Operation fun get(): Int = pool.get().id

    /** Puts spare instance [i] back; "IAE" when the pool says it is already stored (ObjectPool.kt:79). */
    @Operation fun recycle(@Param(name = "idx") i: Int): String = try {
        pool.recycle(spare[i]); "ok"
    } catch (e: IllegalArgumentException) {
        "IAE"
    }

    /** Puts two spare instances back with recycle(list). */
    @Operation fun recycleTwo(@Param(name = "idx") i: Int, @Param(name = "idx") j: Int): String = try {
        val list = java.util.ArrayList<Item>(2)
        list.add(spare[i])
        list.add(spare[j])
        pool.recycle(list); "ok"
    } catch (e: IllegalArgumentException) {
        "IAE"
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
}

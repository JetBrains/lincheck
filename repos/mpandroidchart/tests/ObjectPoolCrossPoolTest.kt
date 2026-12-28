// MPAndroidChart v4.0.1 (MPChartLib) — com.github.mikephil.charting.utils.ObjectPool: the refusal of an instance that
// another pool holds. recycle(obj) checks the instance's plain owner id and then marks it with its own pool id
// (ObjectPool.kt:83, 89, 116-124), under the lock of the pool it recycles into; two pools have two locks.
// KDoc (ObjectPool.kt:79): "@throws IllegalArgumentException if [obj] is already stored in this pool or in another
// pool." One instance that no pool holds is recycled into two pools of capacity 1 at the same time; afterwards each
// pool hands out its top instance.
import com.github.mikephil.charting.utils.ObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ObjectPoolCrossPoolTest {
    private val factory = ItemFactory()
    private val pool1 = ObjectPool.create(1, Item(-1, factory)) // holds item 0
    private val pool2 = ObjectPool.create(1, Item(-1, factory)) // holds item 1
    private val x = Item(100, factory)

    @Operation fun recycle1(): String = try {
        pool1.recycle(x); "ok"
    } catch (e: IllegalArgumentException) {
        "IAE"
    }

    @Operation fun recycle2(): String = try {
        pool2.recycle(x); "ok"
    } catch (e: IllegalArgumentException) {
        "IAE"
    }

    @Operation fun get1(): Int = pool1.get().id
    @Operation fun get2(): Int = pool2.get().id

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(ObjectPoolCrossPoolTest::recycle1) }
                    thread { actor(ObjectPoolCrossPoolTest::recycle2) }
                }
                post {
                    actor(ObjectPoolCrossPoolTest::get1)
                    actor(ObjectPoolCrossPoolTest::get2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// hutool 5.8.48 — cn.hutool.setting.GroupedMap, the grouped key/value map behind Setting.
// Class Javadoc (GroupedMap.java:16-18): "此对象方法线程安全" (the methods of this object are thread-safe).
// One group "g", keys 2..3.
import cn.hutool.setting.GroupedMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class GroupedMapTest {
    private val map = GroupedMap()

    @Operation fun put(@Param(name = "key") k: Int, v: Int): String? = map.put("g", k.toString(), v.toString())
    @Operation fun get(@Param(name = "key") k: Int): String? = map.get("g", k.toString())
    @Operation fun remove(@Param(name = "key") k: Int): String? = map.remove("g", k.toString())
    @Operation fun size(): Int = map.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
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

    companion object { init { HutoolWarmUp.ensure() } }
}

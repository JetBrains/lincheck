// hutool 5.8.48 — GroupedMap.size() returns -1: it recomputes the cached count under the write lock but reads the
// field this.size again after unlocking (GroupedMap.java:67-80, return at line 79), and a concurrent put() marks the
// cache stale with this.size = -1 under the same lock (line 95).
import cn.hutool.setting.GroupedMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingGroupedMapSizeTest {
    private val map = GroupedMap()

    @Operation fun put(k: Int, v: Int): String? = map.put("g", k.toString(), v.toString())
    @Operation fun size(): Int = map.size

    // One entry; one thread asks for the size while the other puts a second key.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingGroupedMapSizeTest::put, 2, 1) }
                parallel {
                    thread { actor(FindingGroupedMapSizeTest::size) }
                    thread { actor(FindingGroupedMapSizeTest::put, 3, 1) }
                }
                post { actor(FindingGroupedMapSizeTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

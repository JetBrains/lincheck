// Jenkins core 2.594 — hudson.util.CopyOnWriteMap.Tree: "Map that has copy-on-write semantics. This class is
// suitable where highly concurrent access is needed, yet the write operation is relatively uncommon"
// (CopyOnWriteMap.java:47-51). Writers are synchronized and publish a new map with update(), which writes two
// volatile fields one after the other: `core` (read by get/containsKey/size) and its read-only `view` (read by
// keySet/values/entrySet and every navigation method of Tree) (lines 78-81). Jenkins.items and the build index
// of AbstractLazyLoadRunMap are CopyOnWriteMap.Tree instances.
import hudson.util.CopyOnWriteMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
@Param(name = "value", gen = IntGen::class, conf = "4:5")
class CopyOnWriteMapTest {
    private val map = CopyOnWriteMap.Tree<Int, Int>()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    /** Reads the view: the key set in iteration order. */
    @Operation fun keys(): String = map.keys.toString()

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

    companion object {
        init {
            val t = CopyOnWriteMapTest()
            t.put(3, 4); t.put(2, 5); t.remove(3)
            check(t.get(2) == 5 && t.keys() == "[2]")
        }
    }
}

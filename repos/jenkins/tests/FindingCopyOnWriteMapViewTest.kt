// Jenkins core 2.594 — hudson.util.CopyOnWriteMap.Tree: update() publishes `core` and then `view` with two separate
// volatile writes (CopyOnWriteMap.java:78-81), so a reader can find a key with get() (core) and then miss it in
// keySet() (view).
import hudson.util.CopyOnWriteMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCopyOnWriteMapViewTest {
    private val map = CopyOnWriteMap.Tree<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun keys(): String = map.keys.toString()

    // An empty map; put(2, 5) races with a reader that calls get(2) and then keySet().
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCopyOnWriteMapViewTest::put, 2, 5) }
                    thread {
                        actor(FindingCopyOnWriteMapViewTest::get, 2)
                        actor(FindingCopyOnWriteMapViewTest::keys)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val t = FindingCopyOnWriteMapViewTest()
            t.put(2, 5)
            check(t.get(2) == 5 && t.keys() == "[2]")
        }
    }
}

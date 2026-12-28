// Verifier's test for F3. Jenkins core 2.594 — hudson.util.CopyOnWriteMap.Tree.replaceBy is documented as
// "Atomically replaces the entire map by the copy of the specified map" (CopyOnWriteMap.java:84), but it publishes
// through update(), which writes the volatile `core` and then the volatile `view` (lines 78-81, Tree.replaceBy at
// 262-267). A reader can see the new map through get() (core) and the replaced map through keySet() (view).
import hudson.util.CopyOnWriteMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections

class FindingCopyOnWriteMapReplaceByTest {
    private val map = CopyOnWriteMap.Tree<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    /** Replaces the whole map by {2=5}. */
    @Operation fun replaceBy25() = map.replaceBy(Collections.singletonMap(2, 5))
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun keys(): String = map.keys.toString()

    // The map holds {3=4}; replaceBy({2=5}) races with a reader that calls get(2) and then keySet().
    // Atomic replacement allows (null, [3]), (null, [2]) and (5, [2]); never (5, [3]).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCopyOnWriteMapReplaceByTest::put, 3, 4) }
                parallel {
                    thread { actor(FindingCopyOnWriteMapReplaceByTest::replaceBy25) }
                    thread {
                        actor(FindingCopyOnWriteMapReplaceByTest::get, 2)
                        actor(FindingCopyOnWriteMapReplaceByTest::keys)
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
            val t = FindingCopyOnWriteMapReplaceByTest()
            t.put(3, 4); t.replaceBy25()
            check(t.get(2) == 5 && t.keys() == "[2]")
        }
    }
}

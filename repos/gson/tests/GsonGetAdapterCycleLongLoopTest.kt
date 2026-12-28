// Verifier's coverage re-run of GsonGetAdapterCycleTest (same operations, same two custom scenarios, same 300
// invocations per scenario) under the classic checker with its loop heuristic relaxed. By default the classic checker
// forces a thread switch on every 10th iteration of a loop (`loopIterationsBeforeThreadSwitch`, open part of L24 (b),
// GUIDE-RUN3.md section 6), and Gson.getAdapter walks its factory list in a loop of 41-44 iterations
// (Gson.java:369-377), so the scout's classic passes never let one thread finish a whole first request while the
// other waits right before its typeTokenCache.get (line 342). With 100 iterations before a switch (and loopBound above
// it), a thread may run the whole loop in one go.
import com.google.gson.Gson
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class GsonGetAdapterCycleLongLoopTest {
    private val gson: Gson = GsonSupport.cycleGson()

    /** `[2,[3,null]]` through the FNode adapter, whose `next` adapter is a FutureTypeAdapter. */
    @Operation fun node(): Int = gson.sum(FNode(2, FNode(3, null)), FNode::class.java)

    /** `["a",["b",["a",null]]]`: FA's adapter holds FB's, which holds a FutureTypeAdapter of FA. */
    @Operation fun a(): Int = gson.sum(FA(FB(FA(null))), FA::class.java)

    /** `["b",["a",["b",null]]]`: the same cycle requested from the other end. */
    @Operation fun b(): Int = gson.sum(FB(FA(FB(null))), FB::class.java)

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 300
                loopIterationsBeforeThreadSwitch = 100
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(GsonGetAdapterCycleLongLoopTest::a) }
                    thread { actor(GsonGetAdapterCycleLongLoopTest::b) }
                }
                post { actor(GsonGetAdapterCycleLongLoopTest::a) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(GsonGetAdapterCycleLongLoopTest::node) }
                    thread { actor(GsonGetAdapterCycleLongLoopTest::node) }
                }
                post { actor(GsonGetAdapterCycleLongLoopTest::node) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

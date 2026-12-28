// gson 2.15.0 — com.google.gson.Gson.getAdapter: the per-instance typeTokenCache (ConcurrentHashMap), the per-thread
// map of in-progress requests (ThreadLocal) and the FutureTypeAdapter proxy, whose plain `delegate` field is set once
// the real adapter exists and which is published to other threads only through typeTokenCache.putAll (Gson.java:340-399,
// 1239-1276). The adapters come from a user factory that asks Gson for the adapter of the type it depends on while it
// is being created (CycleFactory): FNode needs itself, FA needs FB and FB needs FA. Concurrent first requests resolve
// the cycle from either end, and a thread that finds an adapter published by the other thread uses that thread's
// FutureTypeAdapter. Contract: "Gson instances are thread-safe so you can reuse them freely across multiple threads"
// (Gson.java:51-52); getAdapter "may return different TypeAdapter instances" (Gson.java:331-335), so only the
// serialized tokens are compared (folded into an Int by SumWriter, see GsonSupport.kt).
import com.google.gson.Gson
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class GsonGetAdapterCycleTest {
    private val gson: Gson = GsonSupport.cycleGson()

    /** `[2,[3,null]]` through the FNode adapter, whose `next` adapter is a FutureTypeAdapter. */
    @Operation fun node(): Int = gson.sum(FNode(2, FNode(3, null)), FNode::class.java)

    /** `["a",["b",["a",null]]]`: FA's adapter holds FB's, which holds a FutureTypeAdapter of FA. */
    @Operation fun a(): Int = gson.sum(FA(FB(FA(null))), FA::class.java)

    /** `["b",["a",["b",null]]]`: the same cycle requested from the other end. */
    @Operation fun b(): Int = gson.sum(FB(FA(FB(null))), FB::class.java)

    // The same scenarios for the three checkers. One execution of the experimental checker takes seconds here (it
    // records every memory access of getAdapter, and its consistency check dominates; see RESULT.md), so it gets a
    // smaller execution budget than the classic checker.
    private fun options(invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            // getAdapter keeps per-thread state (a ThreadLocal): keep every actor on the thread the scenario names.
            minimizeFailedScenario = false
            // Both threads make the first request of the cycle, from opposite ends.
            addCustomScenario {
                parallel {
                    thread { actor(GsonGetAdapterCycleTest::a) }
                    thread { actor(GsonGetAdapterCycleTest::b) }
                }
                post { actor(GsonGetAdapterCycleTest::a) }
            }
            // Both threads make the first request of the self-referencing type; either may end up with the
            // adapter (and FutureTypeAdapter) the other one published.
            addCustomScenario {
                parallel {
                    thread { actor(GsonGetAdapterCycleTest::node) }
                    thread { actor(GsonGetAdapterCycleTest::node) }
                }
                post { actor(GsonGetAdapterCycleTest::node) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(300), this::class.java)
    @Test fun sc() = options(30).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(30).model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

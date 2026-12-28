// gson 2.15.0 — com.google.gson.Gson.getAdapter, the smallest scenario of GsonGetAdapterCycleTest that the experimental
// checker can explore within the time limit: two threads make the first request for the self-referencing FNode on a
// fresh Gson. Each creates its own FutureTypeAdapter, sets its plain `delegate` (Gson.java:372, field at line 1240) and
// publishes its adapters with typeTokenCache.putAll (line 396); a thread that finds the other's adapter in the cache
// (line 342) reads the other thread's FutureTypeAdapter.delegate (line 1250) when it serializes `next`. Under the
// relaxed model this read is ordered after the write only through the ConcurrentHashMap put/get.
// Contract: "Gson instances are thread-safe so you can reuse them freely across multiple threads" (Gson.java:51-52).
import com.google.gson.Gson
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class GsonGetAdapterSelfRefTest {
    private val gson: Gson = GsonSupport.cycleGson()

    /** `[2,[3,null]]` folded by SumWriter; an unresolved FutureTypeAdapter would throw IllegalStateException. */
    @Operation fun node(): Int = gson.sum(FNode(2, FNode(3, null)), FNode::class.java)

    // The same scenario for the three checkers, with a smaller execution budget for the experimental checker (one of
    // its executions takes about two seconds here, see RESULT.md).
    private fun options(invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(GsonGetAdapterSelfRefTest::node) }
                    thread { actor(GsonGetAdapterSelfRefTest::node) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(300), this::class.java)
    @Test fun sc() = options(50).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(50).model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

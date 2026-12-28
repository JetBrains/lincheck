// gson 2.15.0 — com.google.gson.internal.bind.TreeTypeAdapter: the adapter of a type registered with a JsonSerializer
// and/or JsonDeserializer creates the adapter for the missing direction lazily, in a racy but volatile field:
// `d = delegate = gson.getDelegateAdapter(skipPast, typeToken)` (TreeTypeAdapter.java:60, 112-119; "A race might lead to
// `delegate` being assigned by multiple threads but the last assignment will stick"). Point has only a deserializer,
// so toJson goes through delegate(); the delegate is PointAdapter from PointFactory, registered before the deserializer
// (GsonBuilder gives later registrations precedence), so no reflection is involved. Excluder's lazy delegate
// (Excluder.java:126, 146-153) is the same code and is not tested separately.
// Contract: "The delegate is lazily created ... Field has to be volatile because Gson guarantees to be thread-safe"
// (TreeTypeAdapter.java:56-59); Gson.java:51-52.
import com.google.gson.Gson
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class TreeTypeAdapterLazyDelegateTest {
    private val gson: Gson = GsonSupport.pointGson()
    private val pointTree = GsonSupport.tree(GsonSupport.POINT_JSON)

    /** `[2,3]` through TreeTypeAdapter.write -> delegate(). */
    @Operation fun toJson(): Int = gson.sum(Point(2, 3), Point::class.java)

    /** 23 through the registered JsonDeserializer (reads a tree built in the constructor). */
    @Operation fun fromTree(): Int = gson.fromJson(pointTree, Point::class.java).let { it.x * 10 + it.y }

    // The same scenarios for the three checkers. One execution of the experimental checker takes seconds here (it
    // records every memory access of getAdapter, and its consistency check dominates; see RESULT.md), so it gets a
    // smaller execution budget than the classic checker.
    private fun options(invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            minimizeFailedScenario = false
            // Both threads may create the delegate; the post-part write uses the one that stuck.
            addCustomScenario {
                parallel {
                    thread { actor(TreeTypeAdapterLazyDelegateTest::toJson) }
                    thread { actor(TreeTypeAdapterLazyDelegateTest::toJson); actor(TreeTypeAdapterLazyDelegateTest::fromTree) }
                }
                post { actor(TreeTypeAdapterLazyDelegateTest::toJson) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(300), this::class.java)
    @Test fun sc() = options(25).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(25).model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

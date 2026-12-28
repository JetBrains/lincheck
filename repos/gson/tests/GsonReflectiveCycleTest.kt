// gson 2.15.0 — com.google.gson.Gson.getAdapter through the real ReflectiveTypeAdapterFactory (and ConstructorConstructor
// for fromJson), the case of the brief: concurrent first requests for a self-referencing class (RNode.next: RNode) and
// for two mutually referencing classes (RLeft.right: RRight, RRight.left: RLeft; gson issue 625). Each field adapter
// of a type still being created is the thread's FutureTypeAdapter (ReflectiveTypeAdapterFactory.java:205 calls
// context.getAdapter(fieldType)); its plain `delegate` is set at Gson.java:372 before typeTokenCache.putAll (line 396)
// publishes the adapters. `new Gson()` per invocation: the factory list is the shared static default list
// (GsonBuilder.java:110-127), the caches are per instance (Gson.java:172-176).
// Contract: "Gson instances are thread-safe so you can reuse them freely across multiple threads" (Gson.java:51-52).
// Results are serialized tokens folded into an Int (SumWriter, GsonSupport.kt); fromJson reads a JSON tree built in the
// constructor and its result is serialized again, so the field values Gson wrote with Field.set are read back with
// Field.get.
import com.google.gson.Gson
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class GsonReflectiveCycleTest {
    private val gson = Gson()
    private val nodeTree = GsonSupport.tree(GsonSupport.NODE_JSON)

    /** `{"v":2,"next":{"v":3}}`. */
    @Operation fun nodeToJson(): Int = gson.sum(RNode(2, RNode(3, null)), RNode::class.java)

    /** fromJson of the tree of `{"v":2,"next":{"v":3}}` (ConstructorConstructor, Field.set), serialized again. */
    @Operation fun nodeFromTree(): Int = gson.sum(gson.fromJson(nodeTree, RNode::class.java), RNode::class.java)

    /** `{"id":1,"right":{"id":2,"left":{"id":3}}}`. */
    @Operation fun left(): Int = gson.sum(RLeft(1, RRight(2, RLeft(3, null))), RLeft::class.java)

    /** `{"id":1,"left":{"id":2,"right":{"id":3}}}`. */
    @Operation fun right(): Int = gson.sum(RRight(1, RLeft(2, RRight(3, null))), RRight::class.java)

    // The same scenarios for the three checkers. One execution of the experimental checker takes seconds here (it
    // records every memory access of getAdapter, and its consistency check dominates; see RESULT.md), so it gets a
    // smaller execution budget than the classic checker.
    private fun options(invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            minimizeFailedScenario = false
            // The self-referencing class, written and read concurrently from a fresh Gson.
            addCustomScenario {
                parallel {
                    thread { actor(GsonReflectiveCycleTest::nodeToJson) }
                    thread { actor(GsonReflectiveCycleTest::nodeFromTree) }
                }
                post { actor(GsonReflectiveCycleTest::nodeToJson) }
            }
            // The cycle requested from both ends at once.
            addCustomScenario {
                parallel {
                    thread { actor(GsonReflectiveCycleTest::left) }
                    thread { actor(GsonReflectiveCycleTest::right) }
                }
                post { actor(GsonReflectiveCycleTest::left) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(200), this::class.java)
    @Test fun sc() = options(4).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(4).model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

// gson 2.15.0 — com.google.gson.internal.bind.JsonAdapterAnnotationTypeAdapterFactory: the per-Gson map from a class to
// the TypeAdapterFactory of its class-level @JsonAdapter (a ConcurrentHashMap filled with putIfAbsent,
// JsonAdapterAnnotationTypeAdapterFactory.java:62, 99-103), which getDelegateAdapter consults through
// isClassJsonAdapterFactory (lines 174-209; Gson.java:476-478) to recognise the factory as the class's own and skip
// past the annotation factory. Two paths insert into the map: getTypeAdapter (line 121, when Gson creates the adapter
// of the annotated class) and isClassJsonAdapterFactory (lines 204-206, when getDelegateAdapter is asked about the
// class before any adapter exists). If the factory instance a thread uses were not the one in the map,
// getDelegateAdapter would fall back to getAdapter (Gson.java:500-501) and the wrapper would delegate to itself.
// `GsonBuilder().create()` per invocation: a non-default builder gets its own annotation factory and map
// (Gson.java:268-276); `new Gson()` would share the static one.
// Contract: "Has to be a ConcurrentMap because Gson guarantees to be thread-safe" (lines 56-59); Gson.java:51-52.
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class JsonAdapterFactoryMapTest {
    private val gson: Gson = GsonBuilder().create()
    private val taggedTree = GsonSupport.tree(GsonSupport.TAGGED_JSON)

    /** `["w",{"v":2}]`: the annotation's WrappingFactory around the reflective adapter of Tagged. */
    @Operation fun toJson(): Int = gson.sum(Tagged(2), Tagged::class.java)

    /** fromJson of the tree of `["w",{"v":3}]`, serialized again. */
    @Operation fun fromTree(): Int = gson.sum(gson.fromJson(taggedTree, Tagged::class.java), Tagged::class.java)

    /**
     * getDelegateAdapter with a WrappingFactory that is not the class's own: isClassJsonAdapterFactory answers false
     * (inserting the class's factory first if the map has none), so the call returns getAdapter(Tagged).
     */
    @Operation fun foreignDelegate(): Int = SumWriter().also {
        gson.getDelegateAdapter(WrappingFactory(), TypeToken.get(Tagged::class.java)).write(it, Tagged(4))
    }.sum

    // The same scenarios for the three checkers. One execution of the experimental checker takes seconds here (it
    // records every memory access of getAdapter, and its consistency check dominates; see RESULT.md), so it gets a
    // smaller execution budget than the classic checker.
    private fun options(invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            minimizeFailedScenario = false
            // The two insertion paths race on a fresh map.
            addCustomScenario {
                parallel {
                    thread { actor(JsonAdapterFactoryMapTest::toJson) }
                    thread { actor(JsonAdapterFactoryMapTest::foreignDelegate) }
                }
                post { actor(JsonAdapterFactoryMapTest::fromTree) }
            }
            // Two first requests of the annotated class: two factory instances, one map entry.
            addCustomScenario {
                parallel {
                    thread { actor(JsonAdapterFactoryMapTest::toJson) }
                    thread { actor(JsonAdapterFactoryMapTest::fromTree) }
                }
                post { actor(JsonAdapterFactoryMapTest::foreignDelegate) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(200), this::class.java)
    @Test fun sc() = options(10).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(10).model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

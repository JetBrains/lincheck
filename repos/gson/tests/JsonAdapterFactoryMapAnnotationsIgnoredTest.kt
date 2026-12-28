// Verifier's check of the cause of the scout's F1/G1: JsonAdapterFactoryMapTest (same operations, same two custom
// scenarios) with one change, the annotation lookups of java.lang.Class and java.lang.reflect.Field run as ignored
// sections. Inside an ignored section Lincheck does not replace `hashCode()`, so the JDK's per-class annotation cache
// (`Class.annotationData`, a map keyed by the annotation's Class object, see ToolGapAnnotationCacheTest) is built and
// probed with the real identity hash codes in every context: inside the run, in the sequential specification and on
// the plain JVM. If the scout's "Invalid execution results" came from that cache, this test passes; nothing else in
// gson's code or in the scenarios changes. Fewer invocations than the scout's 200 per scenario, to fit the time limit.
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.junit.Test

class JsonAdapterFactoryMapAnnotationsIgnoredTest {
    private val gson: Gson = GsonBuilder().create()
    private val taggedTree = GsonSupport.tree(GsonSupport.TAGGED_JSON)

    /** `["w",{"v":2}]`: the annotation's WrappingFactory around the reflective adapter of Tagged. */
    @Operation fun toJson(): Int = gson.sum(Tagged(2), Tagged::class.java)

    /** fromJson of the tree of `["w",{"v":3}]`, serialized again. */
    @Operation fun fromTree(): Int = gson.sum(gson.fromJson(taggedTree, Tagged::class.java), Tagged::class.java)

    /** getDelegateAdapter with a WrappingFactory that is not the class's own: returns getAdapter(Tagged). */
    @Operation fun foreignDelegate(): Int = SumWriter().also {
        gson.getDelegateAdapter(WrappingFactory(), TypeToken.get(Tagged::class.java)).write(it, Tagged(4))
    }.sum

    private fun options() = LincheckSettings {
        modelChecking {
            addGuarantee(
                forClasses("java.lang.Class", "java.lang.reflect.Field")
                    .methods("getAnnotation", "getDeclaredAnnotation", "getAnnotations", "getDeclaredAnnotations",
                        "isAnnotationPresent", "getAnnotationsByType", "getDeclaredAnnotationsByType")
                    .ignore()
            )
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 120
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(JsonAdapterFactoryMapAnnotationsIgnoredTest::toJson) }
                    thread { actor(JsonAdapterFactoryMapAnnotationsIgnoredTest::foreignDelegate) }
                }
                post { actor(JsonAdapterFactoryMapAnnotationsIgnoredTest::fromTree) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(JsonAdapterFactoryMapAnnotationsIgnoredTest::toJson) }
                    thread { actor(JsonAdapterFactoryMapAnnotationsIgnoredTest::fromTree) }
                }
                post { actor(JsonAdapterFactoryMapAnnotationsIgnoredTest::foreignDelegate) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

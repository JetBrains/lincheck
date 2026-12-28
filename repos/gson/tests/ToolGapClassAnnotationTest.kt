// Tool gap reproducer (G1 in RESULT.md): under the classic checker, a class-level runtime annotation can be missing in
// one context and present in another. JsonAdapterFactoryMapTest and DiagJsonAdapterSeqTest saw gson ignore the
// @JsonAdapter of Tagged in some executions (or in the sequential specification), which the plain JVM never does.
// This test asks only Class.getAnnotation, right after creating an instance of the annotated class (which makes
// Lincheck's lazy instrumentation retransform the class during the run), for a gson-free class (Marked) and for Tagged.
import com.google.gson.annotations.JsonAdapter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class Marker(val v: Int)

@Marker(7)
class Marked

class ToolGapClassAnnotationTest {
    /** 7, the value of Marked's @Marker; -1 if the annotation is not found. */
    @Operation fun marked(): Int = Marked().javaClass.getAnnotation(Marker::class.java)?.v ?: -1

    /** "WrappingFactory", the value of Tagged's @JsonAdapter; "none" if the annotation is not found. */
    @Operation fun tagged(): String =
        Tagged(1).javaClass.getAnnotation(JsonAdapter::class.java)?.value?.java?.simpleName ?: "none"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3
            minimizeFailedScenario = false
            addCustomScenario {
                parallel { thread { actor(ToolGapClassAnnotationTest::marked); actor(ToolGapClassAnnotationTest::tagged) } }
                post { actor(ToolGapClassAnnotationTest::marked); actor(ToolGapClassAnnotationTest::tagged) }
            }
        }
    }

    private fun plain() = "marked=${marked()} tagged=${tagged()}"

    /** Prints the plain-JVM answers before and after the classic run; fails if the classic checker reports a failure. */
    @Test fun classic() {
        println("TOOLGAP plain before: ${plain()}")
        val failure = options().failureOrNull(this::class.java)
        println("TOOLGAP plain after: ${plain()}")
        if (failure != null) {
            println(failure)
            throw AssertionError("Lincheck found a failure, see the report above")
        }
    }
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { GsonSupport.ensure() } }
}

// Apache Druid, druid-processing 37.0.0 (ExprEval.java is byte-identical in 39.0.0 and on master) —
// org.apache.druid.math.expr.ExprEval.asString() caches its result in two plain fields:
//
//     if (!stringValueCached) {                 // ExprEval.java:736
//       stringValue = Evals.asString(value);    // ExprEval.java:737
//       stringValueCached = true;               // ExprEval.java:738
//     }
//     return stringValue;                       // ExprEval.java:741
//
// ExprEval.ofLongBoolean(boolean) (ExprEval.java:375-378) hands the two static instances LongExprEval.TRUE and
// LongExprEval.FALSE (ExprEval.java:903-904) to every thread that evaluates a boolean-valued expression.
// A static instance cannot be reset between the executions the checker explores, so the test uses
// ExprEval.ofLong(1L): a fresh object of the same private class LongExprEval in the same state as TRUE.
// Two threads call asString(); every sequential execution returns "1" twice.
import org.apache.druid.math.expr.ExprEval
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ExprEvalAsStringTest {
    private val eval: ExprEval<*> = ExprEval.ofLong(1L)

    @Operation fun asString(): String? = eval.asString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ExprEvalAsStringTest::asString) }
                    thread { actor(ExprEvalAsStringTest::asString) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Facts the test relies on, printed into every log; also loads the classes before the checker starts.
            val shared = ExprEval.ofLongBoolean(true)
            val fresh = ExprEval.ofLong(1L)
            val sameInstance = shared === ExprEval.ofLongBoolean(true)
            val sameClass = shared.javaClass == fresh.javaClass
            println("HUNT_FACT ExprEval.ofLongBoolean(true) returns one shared instance: $sameInstance")
            println("HUNT_FACT class of ofLongBoolean(true): ${shared.javaClass.name}; class of ofLong(1): ${fresh.javaClass.name}")
            println("HUNT_FACT ofLong(1).asString() = ${fresh.asString()}")
            check(sameInstance && sameClass) { "ExprEval.ofLongBoolean does not behave as the test assumes" }
        }
    }
}

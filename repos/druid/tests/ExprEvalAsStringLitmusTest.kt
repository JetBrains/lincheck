// Apache Druid, druid-processing 37.0.0 — the scenario of ExprEvalAsStringTest as a litmus program:
// two threads call asString() on one LongExprEval holding 1; the runner collects what the two calls returned
// in every execution the model allows and says whether it explored all of them.
// Expected under sequential consistency: only "1|1".
import org.apache.druid.math.expr.ExprEval
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

const val BOTH_SEE_ONE = "1|1"

fun exprEvalAsStringProgram(): String {
    val eval = ExprEval.ofLong(1L) // same class and state as the shared LongExprEval.TRUE
    var first: String? = "unset"
    var second: String? = "unset"
    val t1 = kotlin.concurrent.thread { first = eval.asString() }
    val t2 = kotlin.concurrent.thread { second = eval.asString() }
    t1.join(); t2.join()
    return "$first|$second"
}

class ExprEvalAsStringLitmusTest {
    private fun verify(model: Model) {
        val e = explore(model) { exprEvalAsStringProgram() }
        println("== ExprEval.asString() from two threads under $model")
        println(e)
        println(e.stats)
        if (e.distinctValues.any { it != BOTH_SEE_ONE }) {
            val g = explore(model, stopOnException = true) {
                val outcome = exprEvalAsStringProgram()
                check(outcome == BOTH_SEE_ONE) { "asString() did not return \"1\" in both threads: $outcome" }
                outcome
            }
            println("== under $model: first execution in which a call does not return \"1\"")
            println(g)
        }
        println("HUNT_PART asString $model outcomes=${e.distinctValues.sorted()} exhausted=${e.exhausted}")
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        check(e.exhausted) { "not exhausted" }
        check(e.distinctValues == setOf(BOTH_SEE_ONE)) { "outcomes other than $BOTH_SEE_ONE: ${e.distinctValues}" }
    }

    @Test fun sc() = verify(Model.SC)

    @Test fun jmm() = verify(Model.JMM)

    /** The same scenario under the mature model checker (interleavings over real memory). */
    @Test fun classic() = ExprEvalAsStringTest().classic()

    companion object {
        init {
            println("HUNT_FACT sequential outcome: ${ExprEval.ofLong(1L).asString()}")
        }
    }
}

// Helpers shared by the litmus-style tests of this directory (not a test).
package cehunt

import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import java.util.concurrent.atomic.AtomicReference

/** Problems found by the litmus programs of one test method; the method fails at the end if there are any. */
class Problems {
    private val list = ArrayList<String>()

    fun add(problem: String) {
        println("PROBLEM: $problem")
        list.add(problem)
    }

    fun failIfAny() = check(list.isEmpty()) { list.joinToString("\n") }
}

/**
 * Starts a thread running [body]. A RuntimeException thrown by the library code is recorded in [error],
 * so that it shows up in the outcome of the program instead of only on stderr.
 */
inline fun guardedThread(error: AtomicReference<String?>, crossinline body: () -> Unit): Thread =
    kotlin.concurrent.thread {
        try {
            body()
        } catch (e: RuntimeException) {
            error.compareAndSet(null, e.toString())
        }
    }

/**
 * Explores [program] under [model], prints the histogram of its outcomes and records a problem for every
 * outcome that [allowed] rejects. For the first rejected outcome the exploration is repeated and stopped at
 * that execution, so that the log contains its execution graph.
 *
 * Both lambdas are inlined into the explored block: the block captures nothing that lives outside of it.
 */
inline fun litmus(
    name: String,
    model: Model,
    problems: Problems,
    invocations: Int,
    crossinline program: () -> String,
    crossinline allowed: (String) -> Boolean,
) {
    println("== $name under $model")
    val e = explore(model, invocations) { program() }
    println(e)
    println(e.stats)
    val rejected = e.distinctValues.filter { !allowed(it) }
    if (rejected.isNotEmpty()) {
        val g = explore(model, invocations, stopOnException = true) {
            val outcome = program()
            check(allowed(outcome)) { "outcome not allowed: $outcome" }
            outcome
        }
        println("== $name under $model: first execution with an outcome that is not allowed")
        println(g)
        problems.add("$name under $model: outcomes not allowed: $rejected")
    }
    if (e.failure != null) problems.add("$name under $model: the model checker reported a failure")
    if (e.exceptions.isNotEmpty()) problems.add("$name under $model: the program threw ${e.exceptions.map { it.toString() }.distinct()}")
    if (!e.exhausted) println("NOTE: $name under $model was not explored exhaustively ($invocations executions)")
    println("HUNT_PART $name $model outcomes=${e.distinctValues.sorted()} exhausted=${e.exhausted}")
}

/** Runs [program] [times] times on real threads (no model checker) and records the outcomes [allowed] rejects. */
fun stress(name: String, problems: Problems, times: Int, program: () -> String, allowed: (String) -> Boolean) {
    val histogram = HashMap<String, Int>()
    repeat(times) {
        val outcome = program()
        histogram[outcome] = (histogram[outcome] ?: 0) + 1
    }
    println("== $name on real threads, $times runs: $histogram")
    val rejected = histogram.keys.filter { !allowed(it) }
    if (rejected.isNotEmpty()) problems.add("$name on real threads: outcomes not allowed: $rejected")
}

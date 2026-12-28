// vert.x 5.2.3 — helpers shared by the tests of this directory (not a test).
import io.netty.util.internal.PlatformDependent
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*

/** Problems found by the parts of one test method; the method fails at the end if there are any. */
class Problems {
    private val list = ArrayList<String>()

    fun add(problem: String) {
        println("PROBLEM: $problem")
        list.add(problem)
    }

    fun failIfAny() = check(list.isEmpty()) { list.joinToString("\n") }
}

/**
 * Explores [program] under [model], prints the histogram of its outcomes and records a problem for every
 * outcome that [allowed] rejects. For a rejected outcome the exploration is repeated and stopped at the first
 * such execution, so that the log contains its execution graph.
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
    if (e.exceptions.isNotEmpty()) {
        problems.add("$name under $model: the program threw ${e.exceptions.map { it.toString() }.distinct()}")
    }
    if (!e.exhausted) println("NOTE: $name under $model was not explored exhaustively ($invocations executions)")
    println("HUNT_PART $name $model outcomes=${e.values.groupingBy { it }.eachCount()} exhausted=${e.exhausted}")
}

/**
 * Like [litmus], for a program with several kinds of rejected outcomes: [category] maps an outcome to 0 (allowed)
 * or to a positive category number. Returns the rejected categories that occurred; the caller prints one
 * execution graph per category with [witness].
 *
 * (The first version repeated the exploration here with the category number captured by the explored block.
 * The block is then a class with a field, and reading a field of the block object makes the checker fail with
 * a NullPointerException in getFieldAccessMemoryLocation: see out/logs/FindingMessageQueueClearTest.*.run1.log.)
 */
inline fun litmusByCategory(
    name: String,
    model: Model,
    problems: Problems,
    invocations: Int,
    crossinline program: () -> String,
    crossinline category: (String) -> Int,
): List<Int> {
    println("== $name under $model")
    val e = explore(model, invocations) { program() }
    println(e)
    println(e.stats)
    val rejected = e.distinctValues.filter { category(it) != 0 }
    if (rejected.isNotEmpty()) problems.add("$name under $model: outcomes not allowed: $rejected")
    if (e.failure != null) problems.add("$name under $model: the model checker reported a failure")
    if (e.exceptions.isNotEmpty()) {
        problems.add("$name under $model: the program threw ${e.exceptions.map { it.toString() }.distinct()}")
    }
    if (!e.exhausted) println("NOTE: $name under $model was not explored exhaustively ($invocations executions)")
    println("HUNT_PART $name $model outcomes=${e.values.groupingBy { it }.eachCount()} exhausted=${e.exhausted}")
    return rejected.map { category(it) }.distinct().sorted()
}

/**
 * Explores [program] under [model] again and stops at the first execution whose outcome [accept] rejects, so
 * that the log contains its execution graph. Both lambdas are inlined into the explored block and must not
 * capture anything: pass constants.
 */
inline fun witness(
    name: String,
    model: Model,
    invocations: Int,
    label: String,
    crossinline program: () -> String,
    crossinline accept: (String) -> Boolean,
) {
    val g = explore(model, invocations, stopOnException = true) {
        val outcome = program()
        check(accept(outcome)) { "outcome not allowed: $outcome" }
        outcome
    }
    println("== $name under $model: first execution with $label")
    println(g)
}

/** The mature model checker (interleavings over real memory) on a litmus program: [body] throws on an outcome that is not allowed. */
fun classicLitmus(name: String, problems: Problems, invocations: Int, body: Runnable) {
    println("== $name under classic")
    try {
        Lincheck.runConcurrentTest(invocations, body)
        println("HUNT_PART $name classic PASS")
    } catch (e: Throwable) {
        println(e)
        println("HUNT_PART $name classic FAIL")
        problems.add("$name under classic: failed")
    }
}

/**
 * Runs each named Lincheck scenario on its own under [model] (`null` = the classic checker), prints one verdict
 * line per scenario and fails at the end if any of them failed.
 */
fun runScenarios(testClass: Class<*>, model: Model?, scenarios: List<Pair<String, LincheckSettings>>) {
    val problems = Problems()
    val label = model?.toString() ?: "classic"
    for ((name, options) in scenarios) {
        println("== $name under $label")
        val failure: String? = if (model == null) {
            try {
                Lincheck.runConcurrentTest(options, testClass)
                null
            } catch (e: Throwable) {
                e.toString()
            }
        } else {
            options.model(model).failureOrNull(testClass)
        }
        if (failure != null) {
            println(failure)
            problems.add("$name under $label: failed")
        }
        println("HUNT_PART $name $label ${if (failure == null) "PASS" else "FAIL"}")
    }
    problems.failIfAny()
}

/** Runs Netty's static initialisers and prints which queue implementations it selected in this JVM (the vert.x queues are built on them). */
object NettyEnv {
    init {
        val chunked = PlatformDependent.newMpscQueue<Any>(16, 1 shl 30)
        val unbounded = PlatformDependent.newMpscQueue<Any>()
        val spsc = PlatformDependent.newSpscQueue<Any>()
        chunked.offer(1); chunked.poll()
        unbounded.offer(1); unbounded.poll()
        spsc.offer(1); spsc.poll()
        println(
            "NETTY_ENV hasUnsafe=${PlatformDependent.hasUnsafe()} javaVersion=${PlatformDependent.javaVersion()} " +
                "mpscChunked(16)=${chunked.javaClass.name} mpscUnbounded=${unbounded.javaClass.name} spsc=${spsc.javaClass.name}"
        )
    }

    fun touch() {}
}

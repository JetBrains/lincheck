// Helpers shared by the kotlinx.coroutines hunt tests (not a test).
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/** Prints the jar kotlinx.coroutines is loaded from: lib-first/…-1.11.0.jar must win over Lincheck's own 1.7.3. */
fun printCoroutinesJar() {
    val cls = kotlinx.coroutines.Job::class.java
    println(
        "HUNT_INFO kotlinx.coroutines.Job loaded from ${cls.protectionDomain?.codeSource?.location}, " +
            "Implementation-Version=${cls.getPackage()?.implementationVersion}, " +
            "bufferedChannel.segmentSize=${System.getProperty("kotlinx.coroutines.bufferedChannel.segmentSize")}"
    )
}

/** Runs the named parts of one test method: every part runs and reports even when an earlier one fails. */
class HuntParts(private val method: String) {
    private val failed = ArrayList<String>()

    fun part(name: String, block: () -> Unit) {
        val start = System.currentTimeMillis()
        try {
            block()
            println("HUNT_PART $method / $name: PASS in ${System.currentTimeMillis() - start} ms")
        } catch (e: Throwable) {
            failed.add(name)
            println("HUNT_PART $method / $name: FAIL in ${System.currentTimeMillis() - start} ms: $e")
        }
    }

    fun finish() {
        if (failed.isNotEmpty()) throw AssertionError("failed parts of $method: $failed")
    }
}

/** Wall-clock budget of one test method, shared by its parts. */
class HuntBudget(private val millis: Long) {
    private val start = System.currentTimeMillis()

    fun remaining(): Long = millis - (System.currentTimeMillis() - start)

    /** The budget of one part: at most [millis], and never more than what is left of this budget. */
    fun slice(millis: Long): HuntBudget = HuntBudget(minOf(millis, remaining()))
}

/**
 * Runs a Lincheck check under the event-structure checker with 5, 15, 60, 240, ... executions per scenario,
 * up to [maxInvocations], while the time [budget] allows it; [checkWith] throws when the checker finds a failure.
 * It also stops when a step takes much longer than the larger number of executions explains,
 * the sign of ever longer executions (see [huntLitmus]).
 */
fun huntLincheck(name: String, maxInvocations: Int, budget: HuntBudget, checkWith: (Int) -> Unit) {
    var invocations = minOf(5, maxInvocations)
    var previousMillis: Long? = null
    while (true) {
        val start = System.currentTimeMillis()
        checkWith(invocations)
        val millis = System.currentTimeMillis() - start
        println("HUNT_LINCHECK $name: passed with at most $invocations executions per scenario in $millis ms")
        val before = previousMillis
        val stop = when {
            invocations >= maxInvocations -> "the cap"
            before != null && millis > 6 * before -> "the time growing faster than the number of executions"
            millis * 6 > budget.remaining() -> "the time budget"
            else -> null
        }
        if (stop != null) {
            println("HUNT_LINCHECK $name => at most $invocations executions per scenario, stopped by $stop")
            return
        }
        previousMillis = millis
        invocations = minOf(if (invocations < 15) 15 else invocations * 4, maxInvocations)
    }
}

/** The number of events of the longest execution, taken from the exploration statistics. */
private fun longestExecution(stats: String): Double? =
    Regex("""Events in exec graph\s+\(max\)\s*=\s*([0-9.]+)""").find(stats)?.groupValues?.get(1)?.toDoubleOrNull()

/**
 * Explores a litmus block under [model].
 * The block returns its outcome and throws on a forbidden one: the exploration then stops at that execution
 * and the report carries its execution graph.
 * The block runs once on real threads first, so that no class is initialized inside the checked code.
 *
 * The exploration starts with 5 executions and is repeated with 15, 60, 240, ... — up to [maxInvocations] —
 * while it is not exhausted and the time [budget] allows it.
 * It also stops when the longest execution keeps growing from one step to the next: the checker explores
 * depth-first, and when two operations can make each other retry again and again it produces ever longer
 * executions, so that exploring more of them only costs time.
 */
fun huntLitmus(name: String, model: Model, maxInvocations: Int, block: () -> String, budget: HuntBudget? = null) {
    println("HUNT_LITMUS $name [$model] warm-up on real threads: ${block()}")
    var cap = minOf(5, maxInvocations)
    var previousLongest: Double? = null
    while (true) {
        val start = System.currentTimeMillis()
        val e = explore(model, invocations = cap, stopOnException = true, block = block)
        val millis = System.currentTimeMillis() - start
        val completed = e.values.size + e.exceptions.size
        println(
            "HUNT_LITMUS $name [$model] at most $cap executions: " +
                "exhausted=${e.exhausted} completed=$completed in $millis ms"
        )
        println("  outcomes=${e.values.groupingBy { it }.eachCount()}")
        if (e.exceptions.isNotEmpty()) println("  exceptions=${e.exceptions.map { it.toString() }}")
        println("  stats=${e.stats}")
        if (e.failure != null) println("  failure:\n${e.failure}")
        check(e.failure == null) { "$name [$model]: the checker reported a failure, see the log" }
        check(e.exceptions.isEmpty()) { "$name [$model]: ${e.exceptions.first()}" }
        val longest = longestExecution(e.stats)
        val before = previousLongest
        val stop = when {
            e.exhausted -> "exhausted"
            cap >= maxInvocations -> "not exhausted: stopped at the cap of $maxInvocations executions"
            longest == null -> "not exhausted: stopped, no statistics"
            longest != null && before != null && longest > 1.7 * before ->
                "not exhausted: stopped because the executions keep growing (longest $before, then $longest events)"
            budget != null && millis * 6 > budget.remaining() -> "not exhausted: stopped by the time budget"
            else -> null
        }
        if (stop != null) {
            println("HUNT_LITMUS $name [$model] => $stop")
            check(completed > 0) { "$name [$model]: no execution completed" }
            return
        }
        previousLongest = longest
        cap = minOf(if (cap < 15) 15 else cap * 4, maxInvocations)
    }
}

/** Runs a litmus block on real JVM threads: a sanity check of the block itself, not a model check. */
fun huntStress(name: String, times: Int, block: () -> String) {
    val outcomes = HashMap<String, Int>()
    repeat(times) {
        val outcome = block()
        outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
    }
    println("HUNT_STRESS $name: $times runs on real threads, outcomes=$outcomes")
}

/**
 * Completion of a coroutine that a litmus block starts without a dispatcher,
 * so the coroutine runs on the thread that starts or resumes it.
 * [state] becomes 1 on normal completion, 2 on cancellation and 3 on any other failure.
 * Errors are rethrown: the checker aborts a thread by throwing one.
 */
class HuntCompletion(
    override val context: CoroutineContext,
    private val state: AtomicInteger,
) : Continuation<Unit> {
    override fun resumeWith(result: Result<Unit>) {
        val failure = result.exceptionOrNull()
        when {
            failure == null -> state.set(1)
            failure is Error -> throw failure
            failure is CancellationException -> state.set(2)
            else -> state.set(3)
        }
    }
}

/**
 * Starts [body] on the current thread, without a dispatcher, and reports its end to [completion].
 *
 * `startCoroutine` cannot be used inside checked code: it creates the coroutine object inside
 * `kotlin.coroutines.intrinsics.createCoroutineUnintercepted`, which the checker runs as an ignored section,
 * so the object stays unknown to it and its first field read fails inside the checker (RESULT.md, tool gaps).
 * Here the coroutine object is created by the `invoke` of the suspend lambda, in analyzed code.
 */
fun huntStart(body: suspend () -> Unit, completion: HuntCompletion) {
    val result = try {
        body.startCoroutineUninterceptedOrReturn(completion)
    } catch (e: Exception) {
        completion.resumeWith(Result.failure(e))
        return
    }
    if (result !== COROUTINE_SUSPENDED) completion.resumeWith(Result.success(Unit))
}

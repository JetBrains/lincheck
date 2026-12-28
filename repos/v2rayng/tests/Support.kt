// Helpers of the v2rayNG hunt tests (not a test).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Model

/** Prints the jar kotlinx.coroutines is loaded from: lib-first/…-1.11.0.jar (the app's version) must win over Lincheck's 1.7.3. */
fun printCoroutinesJar() {
    val cls = kotlinx.coroutines.Job::class.java
    println(
        "HUNT_INFO kotlinx.coroutines.Job loaded from ${cls.protectionDomain?.codeSource?.location}, " +
            "Implementation-Version=${cls.getPackage()?.implementationVersion}"
    )
}

/**
 * Explores every litmus program under [model]: 5, 20, 80, ... executions, up to [cap], while the program's share of
 * [budgetMillis] lasts. A program returns its outcome and throws on a forbidden one; the exploration then stops at
 * that execution and prints its graph. Every program runs once on real threads first, so that no class is
 * initialised inside the checked code. Each exploration is [explorePrimed] with one priming invocation: plain
 * explorations diverged on replay after "#Restarted = 1" (out/logs/RootServiceLifecycleTest.*.run2-*.log, run3-*.log).
 * Fails at the end if any program failed.
 *
 * Pass non-capturing lambdas: an object captured before the execution is a known replay hazard (L16).
 */
fun exploreAll(model: Model, budgetMillis: Long, cap: Int, vararg programs: Pair<String, () -> String>) {
    printCoroutinesJar()
    val problems = mutableListOf<String>()
    val start = System.currentTimeMillis()
    programs.forEachIndexed { i, (name, program) ->
        println("HUNT_LITMUS $name warm-up on real threads: ${program()}")
        val share = (budgetMillis - (System.currentTimeMillis() - start)) / (programs.size - i)
        val partStart = System.currentTimeMillis()
        var n = 5
        while (true) {
            val t0 = System.currentTimeMillis()
            val e = explorePrimed(model, prime = 1, invocations = n, invocationTimeoutMs = 10_000, block = program)
            val ms = System.currentTimeMillis() - t0
            val completed = e.values.size + e.exceptions.size
            println("HUNT_LITMUS $name [$model] at most $n executions: exhausted=${e.exhausted} completed=$completed in $ms ms")
            println("  outcomes=${e.values.groupingBy { it }.eachCount()}")
            if (e.exceptions.isNotEmpty()) println("  exceptions=${e.exceptions.map { it.toString() }.toSet()}")
            println("  stats=${e.stats}")
            if (e.failure != null) println("  failure:\n${e.failure}")
            if (e.failure != null || e.exceptions.isNotEmpty() || completed == 0) {
                problems += name
                break
            }
            val elapsed = System.currentTimeMillis() - partStart
            if (e.exhausted || n >= cap || elapsed + 5 * ms > share) {
                println("HUNT_LITMUS $name [$model] => ${if (e.exhausted) "exhausted" else "not exhausted"} after at most $n executions")
                break
            }
            n = minOf(n * 4, cap)
        }
    }
    check(problems.isEmpty()) { "failed programs under $model: $problems" }
}

/** Runs every program under the classic model checker ([invocations] interleavings each); reports all, then fails. */
fun classicAll(invocations: Int, vararg programs: Pair<String, Runnable>) {
    printCoroutinesJar()
    val problems = mutableListOf<String>()
    for ((name, program) in programs) {
        program.run()
        val t0 = System.currentTimeMillis()
        try {
            Lincheck.runConcurrentTest(invocations, program)
            println("HUNT_CLASSIC $name: $invocations invocations passed in ${System.currentTimeMillis() - t0} ms")
        } catch (e: Throwable) {
            println("HUNT_CLASSIC $name: FAIL in ${System.currentTimeMillis() - t0} ms\n$e")
            problems += name
        }
    }
    check(problems.isEmpty()) { "failed programs under classic: $problems" }
}

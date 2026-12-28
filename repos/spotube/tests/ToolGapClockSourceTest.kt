// Verifier's widening of G1 (ToolGapWallClockReplayTest): which clock reads does the experimental checker make
// deterministic? Lincheck replaces a call of System.currentTimeMillis()/System.nanoTime() made from instrumented
// code by a constant (DeterministicTimeMethodDescriptor.kt:15-22); java.time and kotlin.* are not instrumented
// (TransformationProfile.kt:488-497, :523-531). Each program: one thread stores a time into a plain field, another
// reads the field; both outcomes ("stamped", "unstamped") are expected, so the checker replays at least once.
//   systemMillis, systemNano - direct calls from instrumented code (controls);
//   utilDate                 - java.util.Date(), which calls System.currentTimeMillis() inside java.util (instrumented);
//   clockMillis              - java.time.Clock.systemUTC().millis(), which calls System.currentTimeMillis() inside
//                              java.time (not instrumented);
//   instantNow               - java.time.Instant.now() (the agent's scInstant);
//   kotlinClock              - kotlin.time.Clock.System.now() (TrackAnalysisRepository.kt:63).
// explorePrimed (PrimedExplore.kt) primes each program once in the same instrumentation install.
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.time.Clock

private fun clockOutcome(s: Stamp, writer: Thread): String {
    var seen = 0L
    val reader = thread { seen = s.at }
    writer.join()
    reader.join()
    return if (seen == 0L) "unstamped" else "stamped"
}

fun clockSystemMillis(): String {
    val s = Stamp()
    return clockOutcome(s, thread { s.at = System.currentTimeMillis() })
}

fun clockSystemNano(): String {
    val s = Stamp()
    return clockOutcome(s, thread { s.at = System.nanoTime() })
}

fun clockUtilDate(): String {
    val s = Stamp()
    return clockOutcome(s, thread { s.at = java.util.Date().time })
}

fun clockClockMillis(): String {
    val s = Stamp()
    return clockOutcome(s, thread { s.at = java.time.Clock.systemUTC().millis() })
}

fun clockInstantNow(): String {
    val s = Stamp()
    return clockOutcome(s, thread { s.at = java.time.Instant.now().toEpochMilli() })
}

fun clockKotlinClock(): String {
    val s = Stamp()
    return clockOutcome(s, thread { s.at = Clock.System.now().toEpochMilliseconds() })
}

class ToolGapClockSourceTest {
    @Test fun sc() {
        val failed = mutableListOf<String>()
        // Non-capturing lambdas only: an object captured before the run is a replay hazard of its own (L16).
        val programs = listOf<Pair<String, () -> String>>(
            "systemMillis" to { clockSystemMillis() },
            "systemNano" to { clockSystemNano() },
            "utilDate" to { clockUtilDate() },
            "clockMillis" to { clockClockMillis() },
            "instantNow" to { clockInstantNow() },
            "kotlinClock" to { clockKotlinClock() },
        )
        val budget = HuntBudget(100_000)
        for ((name, program) in programs) {
            println("HUNT_VARIANT $name warm-up on real threads: ${program()}")
            val t0 = System.currentTimeMillis()
            val e = explorePrimed(name, Model.SC, invocations = 20, budget = budget, invocationTimeoutMs = 6_000, block = program)
            val ok = e.failure == null && e.exceptions.isEmpty() && e.values.toSet() == setOf("stamped", "unstamped")
            println(
                "HUNT_VARIANT $name [SC] ${if (ok) "PASS" else "FAIL"} in ${System.currentTimeMillis() - t0} ms: " +
                    "exhausted=${e.exhausted} values=${e.values.groupingBy { it }.eachCount()} " +
                    "failure=${e.failure?.lineSequence()?.firstOrNull { it.isNotBlank() }}"
            )
            if (!ok) failed += name
        }
        check(failed.isEmpty()) { "variants that failed under SC: $failed" }
    }
}

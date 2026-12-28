// Reduced shape of the replay divergence of TrackAnalysisRepositoryTest under sc/jmm (out/logs/run2-clock-replay/:
// "Expected to replay event … Write(AnalysisRecord@251::analysedAtMs, 1797082309710) but got
// Write(AnalysisRecord@251::analysedAtMs, 1797082316925)", then the run hangs until the 120 s timeout).
// TrackAnalysisRepository.put stamps each record with `Clock.System.now()` (TrackAnalysisRepository.kt:63), which
// reads the wall clock through java.time (`Instant.now()`, native `VM.getNanoTimeAdjustment`). Lincheck replaces
// only `System.currentTimeMillis` and `System.nanoTime` by a constant (lincheck-src/lincheck/src/jvm/main/org/
// jetbrains/lincheck/strategy/nativecalls/DeterministicTimeMethodDescriptor.kt:18-21), so the value a thread writes
// differs between an execution and its replay. No Spotube code: one thread stores the time, another reads it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Exploration
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.time.Clock

class Stamp {
    @JvmField var at = 0L
}

private fun outcome(s: Stamp, writer: Thread): String {
    var seen = 0L
    val reader = thread { seen = s.at }
    writer.join()
    reader.join()
    return if (seen == 0L) "unstamped" else "stamped"
}

/** The time as `java.time` reads it. */
fun stampInstant(): String {
    val s = Stamp()
    return outcome(s, thread { s.at = java.time.Instant.now().toEpochMilli() })
}

/** The call TrackAnalysisRepository.put makes (kotlin.time over java.time). */
fun stampKotlinClock(): String {
    val s = Stamp()
    return outcome(s, thread { s.at = Clock.System.now().toEpochMilliseconds() })
}

/** Control: a clock Lincheck makes deterministic. */
fun stampMillis(): String {
    val s = Stamp()
    return outcome(s, thread { s.at = System.currentTimeMillis() })
}

class ToolGapWallClockReplayTest {
    // Each test calls explore with its own lambda: a program passed in would be an object captured before the run.
    private fun report(e: Exploration<String>) {
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "checker failure or exception, see the log" }
        check(e.values.toSet() == setOf("stamped", "unstamped")) { "outcomes ${e.values.toSet()}" }
    }

    @Test fun classicInstant() = Lincheck.runConcurrentTest(200) { stampInstant() }

    @Test fun scInstant() {
        println("warm-up on real threads: ${stampInstant()}")
        report(explore(Model.SC, invocations = 100) { stampInstant() })
    }

    @Test fun scKotlinClock() {
        println("warm-up on real threads: ${stampKotlinClock()}")
        report(explore(Model.SC, invocations = 100) { stampKotlinClock() })
    }

    @Test fun jmmInstant() {
        println("warm-up on real threads: ${stampInstant()}")
        report(explore(Model.JMM, invocations = 100) { stampInstant() })
    }

    @Test fun scMillis() {
        println("warm-up on real threads: ${stampMillis()}")
        report(explore(Model.SC, invocations = 100) { stampMillis() })
    }
}

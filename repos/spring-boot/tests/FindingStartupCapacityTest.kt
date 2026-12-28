// Spring Boot 4.2.0 — BufferingApplicationStartup: two steps that end at the same time are both buffered
// although the buffer has room for one. record() checks `estimatedSize.get() < capacity` and increments the
// counter afterwards (check-then-act on an AtomicInteger), so both threads pass the check.
// The package gives access to the package-private constructor that takes a Clock (a fixed clock here).
package org.springframework.boot.context.metrics.buffering

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class FindingStartupCapacityTest {
    private val startup = BufferingApplicationStartup(1, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))

    /** Starts and ends one step; `end()` records it if the buffer has room. */
    @Operation fun step(s: Int) {
        startup.start(stepName(s)).end()
    }

    /** Names of the buffered steps, in buffer order (`getBufferedTimeline()` does not remove them). */
    @Operation fun snapshot(): String = names(startup.bufferedTimeline)

    // Capacity 1: two steps end at the same time; afterwards the buffer must hold exactly one of them.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStartupCapacityTest::step, 1) }
                    thread { actor(FindingStartupCapacityTest::step, 2) }
                }
                post { actor(FindingStartupCapacityTest::snapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** Step names as constants: no string concatenation inside the analysed code. */
internal fun stepName(s: Int): String = when (s) {
    1 -> "s1"
    2 -> "s2"
    3 -> "s3"
    else -> "s0"
}

/** Comma-separated step names of a timeline, built with a plain loop (no Kotlin collection helpers). */
internal fun names(timeline: StartupTimeline): String {
    val sb = StringBuilder()
    for (event in timeline.events) {
        if (sb.length > 0) sb.append(',')
        sb.append(event.startupStep.name)
    }
    return sb.toString()
}

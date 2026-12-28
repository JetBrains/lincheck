// Spring Boot 4.2.0 — BufferingApplicationStartup: a drain that runs while a step is being recorded resets the
// size counter to 0 after the step has counted itself but before its event is in the queue; the event stays
// in the buffer uncounted, so a later step is buffered too and the buffer holds two steps with capacity 1.
package org.springframework.boot.context.metrics.buffering

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class FindingStartupDrainResetTest {
    private val startup = BufferingApplicationStartup(1, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))

    @Operation fun step(s: Int) {
        startup.start(stepName(s)).end()
    }

    /** `drainBufferedTimeline()`: returns the buffered steps and removes them from the buffer. */
    @Operation fun drain(): String = names(startup.drainBufferedTimeline())

    @Operation fun snapshot(): String = names(startup.bufferedTimeline)

    // Capacity 1: a step ends while the buffer is drained; then a second step ends and the buffer is read.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStartupDrainResetTest::step, 1) }
                    thread { actor(FindingStartupDrainResetTest::drain) }
                }
                post {
                    actor(FindingStartupDrainResetTest::step, 2)
                    actor(FindingStartupDrainResetTest::snapshot)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

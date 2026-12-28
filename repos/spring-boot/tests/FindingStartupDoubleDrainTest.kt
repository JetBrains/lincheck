// Spring Boot 4.2.0 — BufferingApplicationStartup.drainBufferedTimeline(): two drains at the same time.
// The drain walks the ConcurrentLinkedQueue with its weakly consistent iterator and removes with
// Iterator.remove(), so both drains can return the same step: one buffered step is pulled twice.
package org.springframework.boot.context.metrics.buffering

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class FindingStartupDoubleDrainTest {
    // Capacity 8: never reached in the scenario, so only the drain logic is involved.
    private val startup = BufferingApplicationStartup(8, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))

    @Operation fun step(s: Int) {
        startup.start(stepName(s)).end()
    }

    @Operation fun drain(): String = names(startup.drainBufferedTimeline())

    // One buffered step, two concurrent drains: exactly one of them may return it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingStartupDoubleDrainTest::step, 1) }
                parallel {
                    thread { actor(FindingStartupDoubleDrainTest::drain) }
                    thread { actor(FindingStartupDoubleDrainTest::drain) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

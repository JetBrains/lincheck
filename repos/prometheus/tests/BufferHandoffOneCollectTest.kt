// prometheus/client_java 1.10.0 — Buffer: the smallest handoff scenario, one collection racing one observation,
// for the event-structure checkers (BufferHandoffTest times out under sc and jmm, lock-heavy code, L26).
// Uses SummaryLikePoint from BufferHandoffTest.kt (Summary.DataPoint's use of Buffer).
package io.prometheus.metrics.core.metrics

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class BufferHandoffOneCollectTest {
    // Initialises Buffer, the adders and the snapshot classes outside the model checker.
    companion object { init { SummaryLikePoint().apply { observe(1.0); collect() } } }

    private val point = SummaryLikePoint()

    @Operation fun observe(v: Double) = point.observe(v)
    @Operation fun collect(): String = point.collect()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                parallel {
                    thread { actor(BufferHandoffOneCollectTest::collect) }
                    thread { actor(BufferHandoffOneCollectTest::observe, 2.0) }
                }
                post { actor(BufferHandoffOneCollectTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

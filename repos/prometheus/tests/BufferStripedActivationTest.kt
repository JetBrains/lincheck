// prometheus/client_java 1.10.0 — Buffer activates a collection stripe by stripe (one AtomicLong per stripe,
// Buffer.java:211-215). Suspicion: two observers on different stripes, one after the other in real time, are split
// by one collection (the later observation in the snapshot, the earlier one not). The activation loop runs under
// appendLock, which an observer that sees the active bit must take before it can finish, so the split should be
// impossible. Real-time order is checked only by the classic checker (the event-structure checkers verify against
// causal order, addendum B2), so only `classic` is run for this class.
package io.prometheus.metrics.core.metrics

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class BufferStripedActivationTest {
    // Initialises Buffer, the adders and the snapshot classes outside the model checker.
    companion object { init { SummaryLikePoint().apply { observe(1.0); collect() } } }

    private val point = SummaryLikePoint()

    @Operation fun observe(v: Double) = point.observe(v)
    @Operation fun collect(): String = point.collect()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                parallel {
                    thread { actor(BufferStripedActivationTest::collect) }
                    thread { actor(BufferStripedActivationTest::observe, 2.0) }
                    thread { actor(BufferStripedActivationTest::observe, 4.0) }
                }
                post { actor(BufferStripedActivationTest::collect) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// MongoDB Java driver 5.17.0 — RoundTripTimeSampler.RecentSamples (@ThreadSafe, RoundTripTimeSampler.java:46):
// add() removes the oldest sample only when the deque holds exactly MAX_SIZE = 10 samples (:57-60).
// Two concurrent adds at 9 samples both skip the removal; the deque then holds 11 samples, the `==` check never
// holds again, and every later add grows it: the window of "recent" samples is lost for good and getMin() keeps
// returning a sample that is no longer among the last 10.
// Two threads call addSample on the same sampler: DefaultServerMonitor's ServerMonitor thread
// (DefaultServerMonitor.java:283, :335) and its RoundTripTimeMonitor thread (:558, :568).
//
// Contract: @ThreadSafe (com/mongodb/annotations/ThreadSafe.java): "no sequences of accesses ... may put the
// object into an invalid state, regardless of the interleaving of those actions by the runtime";
// SDAM monitoring spec (mongodb/specifications@135c9d8292d1, server-monitoring.md:444):
// "Clients MUST track the minimum RTT out of the (at most) last 10 samples."
package com.mongodb.internal.connection

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRttSamplesOvershootTest {
    private val sampler = RoundTripTimeSampler()

    /** Nine samples: 1, then eight times 50. */
    @Operation fun fill() {
        sampler.addSample(1)
        repeat(8) { sampler.addSample(50) }
    }

    @Operation fun addSample(sample: Int) = sampler.addSample(sample.toLong())

    @Operation fun getMin(): Long = sampler.getMin()

    // Two threads add the 10th and the 11th sample; afterwards the oldest sample (1) must have left the window.
    // ConcurrentLinkedDeque.size() walks all nodes (about 11 loop iterations at 9 samples); with the default
    // loopIterationsBeforeThreadSwitch = 10 the classic checker stops after one invocation when that happens in the
    // initial part (defect L24 b). Every loop here is finite and shorter than 20 iterations, so the threshold is raised to 40 (below loopBound 50).
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopIterationsBeforeThreadSwitch = 40 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingRttSamplesOvershootTest::fill) }
                parallel {
                    thread { actor(FindingRttSamplesOvershootTest::addSample, 50) }
                    thread { actor(FindingRttSamplesOvershootTest::addSample, 50) }
                }
                post {
                    actor(FindingRttSamplesOvershootTest::getMin)
                    actor(FindingRttSamplesOvershootTest::addSample, 50)
                    actor(FindingRttSamplesOvershootTest::getMin)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

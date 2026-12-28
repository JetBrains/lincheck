// MongoDB Java driver 5.17.0 — RoundTripTimeSampler.RecentSamples (@ThreadSafe, RoundTripTimeSampler.java:46):
// add() sees 10 samples (:57) and then calls removeFirst() (:58); a concurrent reset() (:63-65, called by
// RoundTripTimeSampler.reset :28-31) empties the deque in between, and ConcurrentLinkedDeque.removeFirst throws
// NoSuchElementException on an empty deque. addSample then throws out of the sampler before it updates the average.
// reset() runs on the ServerMonitor thread after a failed check (DefaultServerMonitor.java:264) while the
// RoundTripTimeMonitor thread adds samples (:558, :568).
//
// Contract: @ThreadSafe (com/mongodb/annotations/ThreadSafe.java): "no sequences of accesses ... may put the
// object into an invalid state, regardless of the interleaving of those actions by the runtime".
package com.mongodb.internal.connection

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRttSamplesResetTest {
    private val sampler = RoundTripTimeSampler()

    /** Adds [n] samples of 20. */
    @Operation fun fill(n: Int) = repeat(n) { sampler.addSample(20) }

    @Operation fun addSample(sample: Int) = sampler.addSample(sample.toLong())

    @Operation fun reset() = sampler.reset()

    @Operation fun getMin(): Long = sampler.getMin()

    // Ten samples; one thread adds the 11th while another resets the sampler.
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
                initial {
                    actor(FindingRttSamplesResetTest::fill, 5)
                    actor(FindingRttSamplesResetTest::fill, 5)
                }
                parallel {
                    thread { actor(FindingRttSamplesResetTest::addSample, 7) }
                    thread { actor(FindingRttSamplesResetTest::reset) }
                }
                post { actor(FindingRttSamplesResetTest::getMin) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Caffeine 3.3.1 — BoundedBuffer (StripedBuffer of RingBuffers), the cache's read buffer.
// Buffer Javadoc: "A multiple-producer / single-consumer buffer that rejects new elements if it is full or
// fails spuriously due to contention"; offer() returns SUCCESS "if added", FAILED "if the CAS failed".
// The buffer is lossy only through its return value, and drainTo() promises no particular moment at which
// an element becomes visible, so the property checked is conservation: once every thread has finished,
// the consumer has received exactly the elements whose offer() did not report FAILED, each of them once.
// drain() therefore returns nothing; drained() in the final part returns everything the consumer got.
package com.github.benmanes.caffeine.cache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class BoundedBufferConservationTest {
    // The first ring buffer (holding element 0) is created here, outside the checked execution:
    // the RingBuffer constructor cannot run under the checker (see ToolGapVarHandleIntToLongTest).
    private val buffer = BoundedBuffer<Int>().also { check(it.offer(0) == Buffer.SUCCESS) }
    private val received = ArrayList<Int>()     // used by the consumer only

    /** Adds x, retrying while the buffer reports contention; returns the final result (SUCCESS = 0). */
    @Operation fun offer(x: Int): Int {
        while (true) {
            val result = buffer.offer(x)
            if (result != Buffer.FAILED) return result
        }
    }

    @Operation(nonParallelGroup = "consumer") fun drain() = buffer.drainTo { received.add(it) }

    /** Drains what is left and returns everything the consumer has received, sorted. */
    @Operation(nonParallelGroup = "consumer") fun drained(): List<Int> {
        buffer.drainTo { received.add(it) }
        return received.sorted()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
        }
    }
        // one producer against the consumer
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(BoundedBufferConservationTest::offer, 1); actor(BoundedBufferConservationTest::offer, 2) }
                        thread { actor(BoundedBufferConservationTest::drain); actor(BoundedBufferConservationTest::drain) }
                    }
                    post { actor(BoundedBufferConservationTest::drained) }
                }
            }
        }
        // two producers, one of them is also the consumer
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(BoundedBufferConservationTest::offer, 1); actor(BoundedBufferConservationTest::offer, 2) }
                        thread { actor(BoundedBufferConservationTest::offer, 3); actor(BoundedBufferConservationTest::drain) }
                    }
                    post { actor(BoundedBufferConservationTest::drained) }
                }
            }
        }
        // two producers and the consumer
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(BoundedBufferConservationTest::offer, 1) }
                        thread { actor(BoundedBufferConservationTest::offer, 2) }
                        thread { actor(BoundedBufferConservationTest::drain); actor(BoundedBufferConservationTest::drain) }
                    }
                    post { actor(BoundedBufferConservationTest::drained) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

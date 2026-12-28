// Caffeine 3.3.1 — MpscGrowableArrayQueue (maximum capacity 4): offer() reports "full" for a queue
// that completed poll() calls have emptied.
package com.github.benmanes.caffeine.cache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMpscGrowableOfferFullTest {
    private val q = MpscGrowableArrayQueue<Int>(2, 4)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()

    // Three elements in a queue of capacity 4; the consumer polls four times (the last poll finds the queue
    // empty) while a producer offers twice. If the last poll returns null, both offers come after it,
    // so the second offer finds one element in the queue and must succeed.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                initial {
                    actor(FindingMpscGrowableOfferFullTest::offer, 1)
                    actor(FindingMpscGrowableOfferFullTest::offer, 2)
                    actor(FindingMpscGrowableOfferFullTest::offer, 3)
                }
                parallel {
                    thread {
                        actor(FindingMpscGrowableOfferFullTest::poll)
                        actor(FindingMpscGrowableOfferFullTest::poll)
                        actor(FindingMpscGrowableOfferFullTest::poll)
                        actor(FindingMpscGrowableOfferFullTest::poll)
                    }
                    thread {
                        actor(FindingMpscGrowableOfferFullTest::offer, 4)
                        actor(FindingMpscGrowableOfferFullTest::offer, 5)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

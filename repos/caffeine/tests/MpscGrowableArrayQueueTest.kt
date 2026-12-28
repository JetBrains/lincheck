// Caffeine 3.3.1 — MpscGrowableArrayQueue, the shaded JCTools queue that BoundedLocalCache uses as its
// write buffer (package-private, hence the package). Many producers, a single consumer:
// "This implementation is correct for single consumer thread use only" (poll/peek Javadoc).
package com.github.benmanes.caffeine.cache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class MpscGrowableArrayQueueTest {
    // Starts with a chunk of 2 and grows once, up to the maximum capacity of 4 elements.
    private val q = MpscGrowableArrayQueue<Int>(2, 4)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 12
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// commons-pool2 2.13.1 — the pool's own copy of the Harmony/JSR166 LinkedBlockingDeque (package-private, one
// ReentrantLock), capacity 2, non-blocking operations only, checked for linearizability.
package org.apache.commons.pool2.impl

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "2:4")
class LinkedBlockingDequeTest {
    companion object {
        // Initialise the deque's and the lock's classes before the first explored execution (see warmUpPools()).
        init {
            LinkedBlockingDeque<Int>(2).apply {
                offerFirst(2); offerLast(3); offerLast(4); peekFirst(); peekLast()
                removeFirstOccurrence(3); pollFirst(); pollLast(); size
            }
        }
    }

    private val d = LinkedBlockingDeque<Int>(2)

    @Operation fun offerFirst(@Param(name = "v") v: Int): Boolean = d.offerFirst(v)
    @Operation fun offerLast(@Param(name = "v") v: Int): Boolean = d.offerLast(v)
    @Operation fun pollFirst(): Int? = d.pollFirst()
    @Operation fun pollLast(): Int? = d.pollLast()
    @Operation fun peekFirst(): Int? = d.peekFirst()
    @Operation fun peekLast(): Int? = d.peekLast()
    @Operation fun removeFirstOccurrence(@Param(name = "v") v: Int): Boolean = d.removeFirstOccurrence(v)
    @Operation fun size(): Int = d.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/*
 * Lincheck
 *
 * Copyright (C) 2019 - 2026 JetBrains s.r.o.
 *
 * This Source Code Form is subject to the terms of the
 * Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed
 * with this file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package org.jetbrains.lincheck_test.datastructures.eventstructure

import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Options
import org.jetbrains.lincheck.datastructures.StressOptions
import org.jetbrains.lincheck_test.datastructures.eventstructure.support.FAAQueue
import org.jetbrains.kotlinx.lincheck.strategy.IncorrectResultsFailure
import org.junit.Test

/**
 * Should fail with invalid execution results.
 */
class EFaaQueueTest : AbstractEventStructureTest(IncorrectResultsFailure::class) {

    private val faaQueue = FAAQueue<Int>()

    @Operation
    fun dequeue() = faaQueue.dequeue()

    @Operation
    fun enqueue(x: Int) = faaQueue.enqueue(x)

    @Test(timeout = TIMEOUT)
    fun testWithEventStructureStrategyRelaxedJava() = _testWithEventStructureStrategyRelaxedJava()
    @Test(timeout = TIMEOUT)
    fun testWithEventStructureStrategySC() = _testWithEventStructureStrategySC()
    @Test(timeout = TIMEOUT)
    fun testWithModelCheckingStrategy() = _testWithModelCheckingStrategy()
    @Test(timeout = TIMEOUT)
    fun testWithStressStrategy() = _testWithStressStrategy()

    override fun <O : Options<O, *>> O.customize() {
        if (this is StressOptions) {
            invocationsPerIteration(10_000_000)
            iterations(0)
        }
        addCustomScenario {
            initial { actor(EFaaQueueTest::dequeue) }
            parallel {
                thread {
                    actor(EFaaQueueTest::enqueue, 1)
                    actor(EFaaQueueTest::enqueue, 1)
                    actor(EFaaQueueTest::dequeue)
                    actor(EFaaQueueTest::enqueue, 0)
                }
                thread {
                    actor(EFaaQueueTest::enqueue, 1)
                }
            }
            post { actor(EFaaQueueTest::dequeue) }
        }
    }
}

/*
 * Lincheck
 *
 * Copyright (C) 2019 - 2026 JetBrains s.r.o.
 *
 * This Source Code Form is subject to the terms of the
 * Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed
 * with this file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package org.jetbrains.lincheck_test.strategy.eventstructure

import org.jetbrains.lincheck.LincheckSettings.MemoryModel
import org.jetbrains.lincheck.datastructures.scenario
import org.jetbrains.lincheck.scenario.parallelResults
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/** Objects missed by allocation instrumentation must remain accessible during exploration. */
class UnregisteredObjectsTest {

    private enum class Color { RED, GREEN }

    @Test
    fun testEnumValuesArrayRead() {
        // Each thread clones the synthetic `$VALUES` array independently and indexes it directly, so the
        // outcome does not depend on scheduling: the only point of this test is that reading it does not crash.
        litmusTest(assertSame(setOf("RED" to "GREEN"))) {
            lateinit var r0: String
            lateinit var r1: String
            val t1 = thread { r0 = Color.values()[0].name }
            val t2 = thread { r1 = Color.values()[1].name }
            t1.join()
            t2.join()
            r0 to r1
        }
    }

    private class CapturingLambdaHolder {
        var calls: Int = 0
        val task: Supplier<Int> = Supplier { calls + 1 }
    }

    @Test
    fun testLambdaCapturedBeforeExecution() {
        val holder = CapturingLambdaHolder()
        for (model in listOf(MemoryModel.SequentialConsistency, MemoryModel.RelaxedJava)) {
            litmusTest(
                assertSame(setOf(1, 2)), model,
                requireExhaustion = true,
                checkStats = { assertTrue("Expected replay across schedules", it.totalInvocations > 1) },
            ) {
                var result = -1
                val t1 = thread { result = holder.task.get() }
                val t2 = thread { result = holder.task.get() + 1 }
                t1.join()
                t2.join()
                result
            }
        }
    }

    /**
     * A test class whose constructor creates a lambda that captures an atomic directly:
     * the code of the lambda's hidden class is not instrumented, so the atomic is first met at `incrementAndGet`.
     */
    class AtomicCapturedByConstructorLambda {
        private val task: Supplier<Int> = AtomicInteger().let { counter -> Supplier { counter.incrementAndGet() } }

        fun call(): Int = task.get()
    }

    // Regression test for the defect L16 of the JMM bug hunt:
    // the atomic's location was looked up with `get(obj)!!` and threw a `NullPointerException`.
    // The operation-based litmus test runs with an hour-long invocation timeout: without the fix it hangs.
    @Test(timeout = 120_000)
    fun testAtomicCapturedByConstructorLambda() {
        val scenario = scenario {
            parallel {
                thread { actor(AtomicCapturedByConstructorLambda::call) }
                thread { actor(AtomicCapturedByConstructorLambda::call) }
            }
        }
        for (model in listOf(MemoryModel.SequentialConsistency, MemoryModel.RelaxedJava)) {
            litmusTest(AtomicCapturedByConstructorLambda::class.java, scenario, setOf(1 to 2, 2 to 1), model) { results ->
                getValue<Int>(results.parallelResults[0][0]!!) to getValue<Int>(results.parallelResults[1][0]!!)
            }
        }
    }

    // Regression test for the defect L16 of the JMM bug hunt: the monitor of a `Class` object, which a
    // `static synchronized` method takes, is an object the checker has never registered;
    // it was looked up with `get(obj)!!` and threw a `NullPointerException`.
    @Test
    fun testMonitorOfUnregisteredObject() {
        for (model in listOf(MemoryModel.SequentialConsistency, MemoryModel.RelaxedJava)) {
            // two executions, one for each order of the critical sections
            litmusTest(assertSame(setOf(2), executionCount = 2), model, requireExhaustion = true) {
                var counter = 0
                val t1 = thread { synchronized(UnregisteredObjectsTest::class.java) { counter++ } }
                val t2 = thread { synchronized(UnregisteredObjectsTest::class.java) { counter++ } }
                t1.join()
                t2.join()
                counter
            }
        }
    }
}

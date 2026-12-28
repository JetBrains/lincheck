// MongoDB Java driver 5.17.0 — com.mongodb.internal.connection.ExponentiallyWeightedMovingAverage: one AtomicLong
// updated with accumulateAndGet (ExponentiallyWeightedMovingAverage.java:39-46) and set (:35-37); a lock-free
// CAS structure (GUIDE 3a.4), the average part of RoundTripTimeSampler, which the RoundTripTimeSampler fields
// share between the ServerMonitor and RoundTripTimeMonitor threads.
// The classic checker does not switch threads inside accumulateAndGet (addendum B2); sc and jmm do.
package com.mongodb.internal.connection

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "sample", gen = IntGen::class, conf = "1:4")
class ExponentiallyWeightedMovingAverageTest {
    private val average = ExponentiallyWeightedMovingAverage(0.2)

    @Operation fun addSample(@Param(name = "sample") sample: Int): Long = average.addSample(sample * 10L)

    @Operation fun getAverage(): Long = average.getAverage()

    @Operation fun reset() = average.reset()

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

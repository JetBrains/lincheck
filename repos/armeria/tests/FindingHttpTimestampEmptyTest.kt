// Armeria 1.43.1 — HttpTimestampSupplier: the cached HTTP `Date` value lives in two plain fields.
// currentTimestamp() writes `nextUpdateNanos` first and `timestamp` only after formatting the date, so a
// concurrent caller can see the new `nextUpdateNanos` and return the old `timestamp` — "" before the first update.
// The clock is constant (both calls happen in the same second), so the only correct answer is the formatted date.
package com.linecorp.armeria.internal.common.util

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Instant
import java.util.function.LongSupplier
import java.util.function.Supplier

/** `System.nanoTime()` replacement that never moves. */
class FixedNanoTime(private val nanos: Long) : LongSupplier {
    override fun getAsLong(): Long = nanos
}

/** `Instant.now()` replacement that never moves. */
class FixedInstant(private val epochSecond: Long, private val nanoOfSecond: Long) : Supplier<Instant> {
    override fun get(): Instant = Instant.ofEpochSecond(epochSecond, nanoOfSecond)
}

class FindingHttpTimestampEmptyTest {
    // 2023-11-14T22:13:20.5Z; the constructor sets nextUpdateNanos to the current nanoTime, so the first call updates.
    private val supplier = HttpTimestampSupplier(FixedInstant(1_700_000_000L, 500_000_000L), FixedNanoTime(1_000_000_000L))

    @Operation fun currentTimestamp(): String = supplier.currentTimestamp()

    // Two event loops ask for the Date header at the same time, right after the supplier was created.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingHttpTimestampEmptyTest::currentTimestamp) }
                    thread { actor(FindingHttpTimestampEmptyTest::currentTimestamp) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

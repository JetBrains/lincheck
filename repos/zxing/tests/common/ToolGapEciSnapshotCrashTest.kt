// Probe of the checker crash of FindingEciSharedEncoderTest (classic, sc and jmm all end after about 36 s with
// java.util.ConcurrentModificationException at SnapshotTracker.restoreValues(SnapshotTracker.kt:335), before any
// verdict; 36 s is the JVM start plus Lincheck's default invocation timeout of 30 s).
// The same scenario with an invocation timeout of 120 s; the operation prints when it starts and ends, in ms since the
// test class was initialised (inside the analysed invocations System.nanoTime returns one constant, printed as
// -11770926; only a few prints carry real times).
// Result: PASS, 3000 invocations in 165 s. The first real-time print comes 62 s after the class initialisation, and
// with the default timeout the crash comes about 30 s after the JVM start: the first invocation takes longer than 30 s.
// The runner then gives up while a test thread is still running, and the finally block of
// ManagedStrategy.runInvocation restores the snapshot at the same time (a reading of the code, not traced).
package com.google.zxing.common

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class ToolGapEciSnapshotCrashTest {
    companion object {
        @JvmField val T0: Long = System.nanoTime()

        init {
            ECIEncoderSet("\u0100", null, -1)
        }
    }

    @Operation fun probe(): Boolean {
        System.err.println("probe start " + (System.nanoTime() - T0) / 1_000_000)
        val result = ECIEncoderSet("\u0100", null, -1).canEncode('\u0100', 1)
        System.err.println("probe end " + (System.nanoTime() - T0) / 1_000_000)
        return result
    }

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 120_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapEciSnapshotCrashTest::probe) }
                    thread { actor(ToolGapEciSnapshotCrashTest::probe) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
}

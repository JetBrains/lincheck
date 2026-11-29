/*
 * Lincheck
 *
 * Copyright (C) 2019 - 2026 JetBrains s.r.o.
 *
 * This Source Code Form is subject to the terms of the
 * Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed
 * with this file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package org.jetbrains.lincheck_test.strategy.modelchecking

import org.jetbrains.lincheck.Lincheck.runConcurrentTest
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.util.UnsafeHolder
import org.junit.Test

@Suppress("DEPRECATION") // Unsafe
class UnsafeOffHeapAccessTest {
    init {
        UNSAFE.putInt(intAddress, 0)
        UNSAFE.putLong(longAddress, 0L)
        UNSAFE.putInt(null, nullBaseIntAddress, 0)
    }

    @Operation
    fun writeInt(value: Int) {
        UNSAFE.putInt(intAddress, value)
    }

    @Operation
    fun readInt(): Int = UNSAFE.getInt(intAddress)

    @Operation
    fun writeLong(value: Long) {
        UNSAFE.putLong(longAddress, value)
    }

    @Operation
    fun readLong(): Long = UNSAFE.getLong(longAddress)

    @Operation
    fun writeNullBaseInt(value: Int) {
        UNSAFE.putInt(null, nullBaseIntAddress, value)
    }

    @Operation
    fun readNullBaseInt(): Int = UNSAFE.getInt(null, nullBaseIntAddress)

    @Test
    fun modelCheckingTest() = runConcurrentTest(settings(partialOrderReduction = false), this::class)

    @Test
    fun experimentalModelCheckingTest() = runConcurrentTest(settings(partialOrderReduction = true), this::class)

    private fun settings(partialOrderReduction: Boolean) = LincheckSettings {
        modelChecking { enablePartialOrderReduction(partialOrderReduction) }
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 100
        }
    }

    companion object {
        private val UNSAFE = UnsafeHolder.UNSAFE
        private val intAddress = UNSAFE.allocateMemory(4)
        private val longAddress = UNSAFE.allocateMemory(8)
        private val nullBaseIntAddress = UNSAFE.allocateMemory(4)
    }
}

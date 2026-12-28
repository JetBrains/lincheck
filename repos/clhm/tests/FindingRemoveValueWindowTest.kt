// ConcurrentLinkedHashMap 1.4.2 — remove(key, value) first retires the entry (CAS of its WeightedValue to a
// negative weight, ConcurrentLinkedHashMap.java:774 -> 495) and only then unlinks it from the backing map
// (line 775). In between, replace(key, v) treats the entry as absent (line 806: returns null) while get(key)
// still finds it and returns the old value (lines 672-677). A thread that is told "no mapping" by replace then
// reads the removed value back with get.
package com.googlecode.concurrentlinkedhashmap

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRemoveValueWindowTest {
    private val map = clhm(16)

    @Operation fun put(k: Int, v: Int): Int? { pinThreadHash(); return map.put(k, v) }
    @Operation fun removeIf(k: Int, v: Int): Boolean { pinThreadHash(); return map.remove(k, v) }
    @Operation fun replace(k: Int, v: Int): Int? = map.replace(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    // Key 2 maps to 5. One thread removes the mapping 2 -> 5; the other replaces the value of key 2 and reads it.
    // If replace returns null, the mapping was already gone, and nothing puts it back: get must return null.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingRemoveValueWindowTest::put, 2, 5) }
                parallel {
                    thread { actor(FindingRemoveValueWindowTest::removeIf, 2, 5) }
                    thread {
                        actor(FindingRemoveValueWindowTest::replace, 2, 6)
                        actor(FindingRemoveValueWindowTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ClhmWarmUp.ensure() } }
}

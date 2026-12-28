// ConcurrentLinkedHashMap 1.4.2 — ConcurrentHashMapV8, the package-private Java 6 backport of JDK 8's
// ConcurrentHashMap that the jar bundles as the backing store of every ConcurrentLinkedHashMap
// (ConcurrentLinkedHashMap.java:221). Checked for linearizability under SC and under the relaxed JMM.
// Two keys in a table of 16 bins: no collisions, no resize, no tree bins; size() is left out (documented as
// "typically useful only when a map is not undergoing concurrent updates").
package com.googlecode.concurrentlinkedhashmap

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
@Param(name = "value", gen = IntGen::class, conf = "5:7")
class ConcurrentHashMapV8Test {
    private val map = ConcurrentHashMapV8<Int, Int>().also { initTable(it) }

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? {
        pinThreadHash(); return map.put(k, v)
    }
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? {
        pinThreadHash(); return map.putIfAbsent(k, v)
    }
    @Operation fun remove(@Param(name = "key") k: Int): Int? {
        pinThreadHash(); return map.remove(k)
    }
    @Operation fun removeIf(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean {
        pinThreadHash(); return map.remove(k, v)
    }
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun replaceIf(
        @Param(name = "key") k: Int, @Param(name = "value") expected: Int, @Param(name = "value") update: Int,
    ): Boolean = map.replace(k, expected, update)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ClhmWarmUp.ensure() } }
}

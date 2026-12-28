// ConcurrentLinkedHashMap 1.4.2 — the map operations of ConcurrentLinkedHashMap, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
// The capacity (16) is never reached with keys 2..3 (and the table-initializing key 9), so nothing is evicted:
// only the ConcurrentMap semantics is tested; the read and write buffers and their drains still run on every call.
// remove(key, value) is left out here: it fails under plain interleavings (FindingRemoveValueWindowTest).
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
class ClhmMapTest {
    private val map = clhm(16).also { initTable(it) }

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? {
        pinThreadHash(); return map.put(k, v)
    }
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? {
        pinThreadHash(); return map.putIfAbsent(k, v)
    }
    @Operation fun remove(@Param(name = "key") k: Int): Int? {
        pinThreadHash(); return map.remove(k)
    }
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = map.containsKey(k)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun replaceIf(
        @Param(name = "key") k: Int, @Param(name = "value") expected: Int, @Param(name = "value") update: Int,
    ): Boolean = map.replace(k, expected, update)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // 8 x 1000 timed out under sc and jmm (logs in out/logs/ClhmMapTest-8x1000/, classic PASS there).
            randomScenarios = 3
            invocationsPerScenario = 300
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

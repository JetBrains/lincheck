// glide sqljournaldiskcache 5.0.10 — two concurrent get()s of a key whose file exists but whose Entry state is still
// UNKNOWN. JournaledLruDiskCache.get writes the entry's state under the *read* lock (lines 233-246): the first reader
// stores `file` and then `state` (EntryCache.java:70-73, plain fields), the second reads `state` and then `file`
// (lines 62-68, 58-60). Two read locks do not order these accesses. Both gets must return the file.
package com.bumptech.glide.integration.sqljournaldiskcache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingEntryCacheGetRaceTest : JournaledCacheOps() {
    @Operation fun get(k: Int): String? = doGet("k$k")

    // jmm found the failure within 10_000 invocations; sc and classic did not finish 10_000 invocations of this
    // lock-heavy scenario within the 120 s limit (both timed out without a failure), so they run 1_000.
    private fun options(invocations: Int) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            addCustomScenario {
                parallel {
                    thread { actor(FindingEntryCacheGetRaceTest::get, 2) }
                    thread { actor(FindingEntryCacheGetRaceTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(1_000), this::class.java)
    @Test fun sc() = options(1_000).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(10_000).model(Model.JMM).checkOrFail(this::class.java)
    // Both in one JVM, to fit the run budget of the hunt.
    @Test fun scThenClassic() { sc(); classic() }
}

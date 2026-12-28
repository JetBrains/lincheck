// glide sqljournaldiskcache 5.0.10 — a clear() during a put leaves the key's Entry with a broken lock count.
// Thread 1 puts k3; thread 2 clears the cache and then puts k3 itself. Every sequential order completes normally.
// JournaledLruDiskCache.abortPutIfNotCommitted releases "the" entry of the key by looking it up again
// (JournaledLruDiskCache.java:399-400); after clear() (EntryCache.java:17-20) the lookup returns another Entry, so
// thread 1 releases a lock it does not hold, and the Entry's lockCount goes below zero.
package com.bumptech.glide.integration.sqljournaldiskcache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingEntryCacheClearTest : JournaledCacheOps() {
    @Operation fun put(k: Int): Boolean = doPut("k$k")
    @Operation fun get(k: Int): String? = doGet("k$k")
    @Operation fun clear() = doClear()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingEntryCacheClearTest::put, 3) }
                    thread { actor(FindingEntryCacheClearTest::clear); actor(FindingEntryCacheClearTest::put, 3) }
                }
                post { actor(FindingEntryCacheClearTest::get, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

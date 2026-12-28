// glide sqljournaldiskcache 5.0.10 — EntryCache: the per-key read/write locks of JournaledLruDiskCache.
// Each Entry counts its lock holders under its own monitor and creates a fresh ReentrantReadWriteLock in the plain
// field `readWriteLock` when the count goes 0 -> 1 (EntryCache.java:105-111), clears it at 1 -> 0 (113-119); the
// lock methods read that field outside the monitor (83-103). Entry.state/file are plain fields that
// JournaledLruDiskCache reads and writes under the entry's lock, also under the read lock in get() (lines 233-246).
// Operations: get/put/delete as JournaledLruDiskCache performs them (EntryCacheSupport.kt), no clear().
package com.bumptech.glide.integration.sqljournaldiskcache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class EntryCacheTest : JournaledCacheOps() {
    @Operation fun get(@Param(name = "key") k: Int): String? = doGet("k$k")
    @Operation fun put(@Param(name = "key") k: Int): Boolean = doPut("k$k")
    @Operation fun delete(@Param(name = "key") k: Int): Boolean = doDelete("k$k")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 250
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A writer and a reader of the same key, then the entry goes back to inactive and is locked again.
            addCustomScenario {
                parallel {
                    thread { actor(EntryCacheTest::put, 3); actor(EntryCacheTest::get, 3) }
                    thread { actor(EntryCacheTest::get, 3); actor(EntryCacheTest::delete, 3) }
                }
                post { actor(EntryCacheTest::get, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

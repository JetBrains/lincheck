// Verifier's check of F1's worst effect (glide sqljournaldiskcache 5.0.10): a third thread that looked up the key's
// entry before clear() waits on the write lock of the put that clear() overlapped, and that lock is never released.
// Thread 1 puts k3 (beginPut takes the write lock of entry E1, JournaledLruDiskCache.java:297-298); thread 3 gets k3
// and finds the same E1 (line 232), so its read lock waits (233, EntryCache.java:83-86); thread 2 clears the cache
// (EntryCache.clear drops E1, EntryCache.java:17-20) and puts k3 itself (a new entry E2). Thread 1's
// abortPutIfNotCommitted releases the lock of entries.get(key) = E2 (lines 399-400), not E1's.
// Every operation returns nothing and swallows the RuntimeExceptions of F1 (NullPointerException,
// IllegalMonitorStateException), so the only failure Lincheck can report is a hang.
// loopBound is raised so that a waiter's AQS loop is not cut while the lock holder still runs (GUIDE-RUN3.md §6).
// Expected in every sequential order: all four calls complete. Observed: see out/verify-logs.
package com.bumptech.glide.integration.sqljournaldiskcache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class VerifyEntryCacheClearHangTest : JournaledCacheOps() {
    @Operation fun put(k: Int) { try { doPut("k$k") } catch (e: RuntimeException) {} }
    @Operation fun get(k: Int) { try { doGet("k$k") } catch (e: RuntimeException) {} }
    @Operation fun clear() = doClear()

    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopBound = 300 } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyEntryCacheClearHangTest::put, 3) }
                    thread { actor(VerifyEntryCacheClearHangTest::clear); actor(VerifyEntryCacheClearHangTest::put, 3) }
                    thread { actor(VerifyEntryCacheClearHangTest::get, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
}

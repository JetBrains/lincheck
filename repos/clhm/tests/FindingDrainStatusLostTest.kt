// ConcurrentLinkedHashMap 1.4.2 — the drain-status hand-off between a writer and the thread that holds the
// eviction lock. A writer queues its task (writeBuffer.add, a CAS), marks a drain as needed with a release store
// (drainStatus.lazySet(REQUIRED), ConcurrentLinkedHashMap.java:402-404) and gives up when tryLock fails.
// The lock holder has stored PROCESSING with lazySet (line 415) before it polls the write buffer, and resets the
// status with compareAndSet(PROCESSING, IDLE) (line 418). Under SC a task queued after the holder's last poll
// always leaves the status REQUIRED, so the next successful get drains it. If the holder's PROCESSING store
// becomes visible after the writer's REQUIRED store while its poll already missed the task (store -> load
// reordering, the "R" shape of store buffering), the status ends IDLE with the task still queued, and reads no
// longer drain: the map stays above its capacity until the next write (or 32 reads of one read buffer).
// The question asked: after both puts and one get, does the map of capacity 2 hold 2 entries?
package com.googlecode.concurrentlinkedhashmap

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDrainStatusLostTest {
    private val map = clhm(2)

    @Operation fun put(k: Int, v: Int): Int? { pinThreadHash(); return map.put(k, v) }

    /**
     * Reads key 2, then counts the keys present. While a write task is still queued, the weighted size is at most 2,
     * so nothing has been evicted yet and key 2 is present: its get records the read and, when the status says a
     * drain is required, drains the write buffer, which evicts one entry.
     */
    @Operation fun getThenCount(): Int {
        map.get(2)
        return (2..4).count { map.containsKey(it) }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(FindingDrainStatusLostTest::put, 2, 5) }
                parallel {
                    thread { actor(FindingDrainStatusLostTest::put, 3, 6) }
                    thread { actor(FindingDrainStatusLostTest::put, 4, 7) }
                }
                post { actor(FindingDrainStatusLostTest::getThenCount) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ClhmWarmUp.ensure() } }
}

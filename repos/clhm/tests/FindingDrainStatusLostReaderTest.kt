// ConcurrentLinkedHashMap 1.4.2 — the drain-status hand-off of FindingDrainStatusLostTest, with a lock holder that
// has no write task of its own to poll: a reader whose get saw the status REQUIRED left by the writer's first put
// (drainOnReadIfNeeded, ConcurrentLinkedHashMap.java:387-393) and took the eviction lock after the writer had
// drained that put itself. Between the reader's lazySet(PROCESSING) (line 415) and its empty poll of the write
// buffer there are only lazySets (line 457), no CAS; FindingDrainStatusLostTest has the drainer's own casItem in
// between, which x86 and Arm order but the checker does not (herd/DrainLostOwnTask.*).
// The writer's second put queues its task while the reader holds the lock; the question asked: after both
// threads and one get, does the map of capacity 2 hold 2 entries?
package com.googlecode.concurrentlinkedhashmap

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDrainStatusLostReaderTest {
    private val map = clhm(2)

    @Operation fun put(k: Int, v: Int): Int? { pinThreadHash(); return map.put(k, v) }
    @Operation fun get(k: Int): Int? = map.get(k)

    /** As in FindingDrainStatusLostTest: reads key 2 (draining if the status requires it), then counts the keys. */
    @Operation fun getThenCount(): Int {
        map.get(2)
        return (2..4).count { map.containsKey(it) }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1500
            addCustomScenario {
                initial { actor(FindingDrainStatusLostReaderTest::put, 2, 5) }
                parallel {
                    thread {
                        actor(FindingDrainStatusLostReaderTest::put, 3, 6)
                        actor(FindingDrainStatusLostReaderTest::put, 4, 7)
                    }
                    thread { actor(FindingDrainStatusLostReaderTest::get, 2) }
                }
                post { actor(FindingDrainStatusLostReaderTest::getThenCount) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ClhmWarmUp.ensure() } }
}

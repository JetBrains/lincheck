// ConcurrentLinkedHashMap 1.4.2 (verifier's test) — clear() keeps an entry whose put() has already returned.
// put() stores its node in the hash table at once (ConcurrentLinkedHashMap.java:725) and links it into the eviction
// deque later, through an AddTask (727). When tryLock fails because the other thread is draining and has already
// made its last writeBuffer.poll() (413, 476-479), the task stays in the write buffer. clear() removes from the hash
// table only the nodes it polls from the deque (631-634) and runs the pending tasks afterwards (644-647): the AddTask
// links the node into the deque, and nothing removes it from the table. Both puts return before clear() starts,
// so get(2) and get(3) after clear() must both return null.
package com.googlecode.concurrentlinkedhashmap

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingClearKeepsPendingPutTest {
    private val map = clhm(16).also { initTable(it) }

    @Operation fun put(k: Int, v: Int): Int? { pinThreadHash(); return map.put(k, v) }
    @Operation fun clear() { pinThreadHash(); map.clear() }
    @Operation fun get(k: Int): Int? = map.get(k)

    // clear() walks all READ_BUFFER_SIZE = 128 slots of the read buffer (lines 637-641; one buffer with
    // -XX:ActiveProcessorCount=1): the default loop bound of 50 would report it as a hang (L32).
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 500
                loopIterationsBeforeThreadSwitch = 500
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingClearKeepsPendingPutTest::put, 2, 5) }
                    thread { actor(FindingClearKeepsPendingPutTest::put, 3, 6) }
                }
                post {
                    actor(FindingClearKeepsPendingPutTest::clear)
                    actor(FindingClearKeepsPendingPutTest::get, 2)
                    actor(FindingClearKeepsPendingPutTest::get, 3)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ClhmWarmUp.ensure() } }
}

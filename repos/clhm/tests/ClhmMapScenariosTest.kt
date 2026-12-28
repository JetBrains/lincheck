// ConcurrentLinkedHashMap 1.4.2 — targeted custom scenarios for the map operations, checked for linearizability
// under SC and under the relaxed JMM (the random scenarios of ClhmMapTest time out under sc and jmm).
// Capacity 16, keys 2..3: nothing is evicted.
//  1. The shape of the first run's Caffeine finding F05 (store buffering across two entries): both keys present,
//     each thread overwrites its own key and then reads the other key. Here an overwrite is a compareAndSet of the
//     entry's AtomicReference (ConcurrentLinkedHashMap.java:739) and a read is a volatile get (line 1179).
//  2. remove racing with putIfAbsent and get on the same key: out-of-order AddTask / RemovalTask, a retired entry
//     seen by putIfAbsent (line 729-731), and both threads draining the write buffer.
package com.googlecode.concurrentlinkedhashmap

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ClhmMapScenariosTest {
    private val map = clhm(16)

    @Operation fun put(k: Int, v: Int): Int? { pinThreadHash(); return map.put(k, v) }
    @Operation fun putIfAbsent(k: Int, v: Int): Int? { pinThreadHash(); return map.putIfAbsent(k, v) }
    @Operation fun remove(k: Int): Int? { pinThreadHash(); return map.remove(k) }
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 700
            addCustomScenario {
                initial {
                    actor(ClhmMapScenariosTest::put, 2, 5)
                    actor(ClhmMapScenariosTest::put, 3, 5)
                }
                parallel {
                    thread {
                        actor(ClhmMapScenariosTest::put, 2, 6)
                        actor(ClhmMapScenariosTest::get, 3)
                    }
                    thread {
                        actor(ClhmMapScenariosTest::put, 3, 6)
                        actor(ClhmMapScenariosTest::get, 2)
                    }
                }
            }
            addCustomScenario {
                initial { actor(ClhmMapScenariosTest::put, 2, 5) }
                parallel {
                    thread { actor(ClhmMapScenariosTest::remove, 2) }
                    thread {
                        actor(ClhmMapScenariosTest::putIfAbsent, 2, 6)
                        actor(ClhmMapScenariosTest::get, 2)
                    }
                }
                post { actor(ClhmMapScenariosTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ClhmWarmUp.ensure() } }
}

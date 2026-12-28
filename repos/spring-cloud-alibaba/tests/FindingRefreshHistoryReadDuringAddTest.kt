// spring-cloud-alibaba 2025.1.0.0 — NacosRefreshHistory: the endpoint's read of the history while a config change
// adds a record. One record is in the history; a Nacos notification thread adds a second one
// (NacosContextRefresher.java:125 -> NacosRefreshHistory.java:72) while an HTTP thread serves /actuator/nacosconfig,
// whose JSON writer iterates the live LinkedList returned by getRecords() (NacosConfigEndpoint.java:70).
// Sequentially the reader sees [2] or [3, 2]; the unsynchronised LinkedList lets its loop throw a CME (observed), or
// an NPE when the add has done size++ but not yet modCount++ (LinkedList.java:137-138; derived, not observed).
package com.alibaba.cloud.nacos.refresh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRefreshHistoryReadDuringAddTest : RefreshHistoryOps() {
    @Operation fun add2() = doAdd(2)
    @Operation fun add3() = doAdd(3)
    @Operation fun records(): List<String> = doRecords()
    @Operation fun size(): Int = doSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingRefreshHistoryReadDuringAddTest::add2) }
                parallel {
                    thread { actor(FindingRefreshHistoryReadDuringAddTest::add3) }
                    thread { actor(FindingRefreshHistoryReadDuringAddTest::records) }
                }
                post { actor(FindingRefreshHistoryReadDuringAddTest::size) }
            }
        }
    }.ignoreFormatAndDigest()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

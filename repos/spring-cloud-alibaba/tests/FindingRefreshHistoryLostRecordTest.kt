// spring-cloud-alibaba 2025.1.0.0 — NacosRefreshHistory: two config changes recorded at the same time.
// Two threads call addRefreshRecord (NacosRefreshHistory.java:71-77) on an empty history; both LinkedList.addFirst
// calls read the same `first` and one record is lost, or `size` disagrees with the linked nodes.
// Sequentially the history ends as [3, 2] or [2, 3] with size 2.
// In the Nacos 3.1.1 client two listener threads run at the same time only when a client listens to more than one
// task's worth of configs (one sync executor per task, ClientWorker.ensureSyncExecutor); the public deprecated add()
// (lines 62-69) has the same code.
// Versions: v1 (out/logs/v1-format-ignored/) used ignoreFormatAndDigest(): classic analysed the SimpleDateFormat
// constructor and did not reach the interleaving in 10 000 invocations, sc and jmm hit the Locale tool gap. This
// version ignores the whole ThreadLocal.get, as NacosRefreshHistoryTest does; only classic is evidence for it (under
// sc/jmm that set fails with replay errors, ToolGapIgnoredSectionClockTest).
package com.alibaba.cloud.nacos.refresh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRefreshHistoryLostRecordTest : RefreshHistoryOps() {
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
                parallel {
                    thread { actor(FindingRefreshHistoryLostRecordTest::add2) }
                    thread { actor(FindingRefreshHistoryLostRecordTest::add3) }
                }
                post {
                    actor(FindingRefreshHistoryLostRecordTest::records)
                    actor(FindingRefreshHistoryLostRecordTest::size)
                }
            }
        }
    }.ignoreTimestampAndDigest()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

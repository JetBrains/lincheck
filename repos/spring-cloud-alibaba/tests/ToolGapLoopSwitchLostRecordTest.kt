// Verifier's check of the testing agent's tool gap 3: v1 of FindingRefreshHistoryLostRecordTest (guarantees
// ignoreFormatAndDigest(), so each thread's SimpleDateFormat constructor runs analysed inside its add) passed classic
// with 10 000 invocations, not exhausted (out/logs/v1-format-ignored/...FindingRefreshHistoryLostRecordTest.classic.log),
// while v2 (constructor ignored) fails in 20 s. The suspected cause is the classic checker's forced thread switch at
// every 10th loop iteration (L24 (b), shizuku ToolGapLoopSwitchTest): the lost count needs thread A to run its whole
// add, including the constructor's loops over the 19-character pattern, while thread B stays paused between its read
// and its write of LinkedList.size. This class is v1 with loopIterationsBeforeThreadSwitch raised to 100 (loopBound
// above it); a FAIL here, against the PASS of v1, shows that the forced loop switch hid the interleaving.
package com.alibaba.cloud.nacos.refresh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class ToolGapLoopSwitchLostRecordTest : RefreshHistoryOps() {
    @Operation fun add2() = doAdd(2)
    @Operation fun add3() = doAdd(3)
    @Operation fun records(): List<String> = doRecords()
    @Operation fun size(): Int = doSize()

    private fun options(switchAfter: Int) = LincheckSettings {
        modelChecking {
            loopDetection {
                loopIterationsBeforeThreadSwitch = switchAfter
                loopBound = 3 * switchAfter
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapLoopSwitchLostRecordTest::add2) }
                    thread { actor(ToolGapLoopSwitchLostRecordTest::add3) }
                }
                post {
                    actor(ToolGapLoopSwitchLostRecordTest::records)
                    actor(ToolGapLoopSwitchLostRecordTest::size)
                }
            }
        }
    }.ignoreFormatAndDigest()

    @Test fun classicSwitch100() = Lincheck.runConcurrentTest(options(100), this::class.java)
}

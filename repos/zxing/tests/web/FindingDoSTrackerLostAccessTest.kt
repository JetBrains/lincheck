// zxingorg 3.5.4 — com.google.zxing.web.DoSTracker: an access that races with the end of a period is reported as
// banned, but its count is dropped with the counter the timer task removes, so the client's next access is allowed.
// isBanned() fetches the counter under the lock and increments it after the lock is released
// (DoSTracker.java:65-72); TrackerTask removes a counter at or below the limit under the same lock (lines 100-103).
package com.google.zxing.web

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.TimerTask
import java.util.logging.Logger

class FindingDoSTrackerLostAccessTest {
    companion object {
        private val log: Logger = quietDoSTrackerLog()
    }

    private val timer = newCapturingTimer()
    private val tracker = DoSTracker(timer, "test", 1, 60_000L, 100, null)
    private val task: TimerTask = timer.task!!

    @Operation fun isBanned(h: Int): Boolean = tracker.isBanned(host(h))
    @Operation(nonParallelGroup = "timer") fun tick() = task.run()

    // Limit 1 access per period. Client "a" has made one access (its counter is 1). It accesses again while the
    // period ends, and once more afterwards. Sequentially there are two outcomes:
    //   isBanned first: true (counter 2), the task subtracts the limit (counter 1), then true (counter 2);
    //   tick first:     the task removes the counter (1 <= 1), false (new counter 1), then true (counter 2).
    // So the access after the period is banned in every order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingDoSTrackerLostAccessTest::isBanned, 0) }
                parallel {
                    thread { actor(FindingDoSTrackerLostAccessTest::isBanned, 0) }
                    thread { actor(FindingDoSTrackerLostAccessTest::tick) }
                }
                post { actor(FindingDoSTrackerLostAccessTest::isBanned, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

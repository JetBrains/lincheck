// zxingorg 3.5.4 — com.google.zxing.web.DoSTracker, the rate limiter of zxing.org: DoSFilter (every request, by
// client address) and DecodeServlet (by destination host of a URL to decode) call isBanned() from the servlet
// container's request threads, and a java.util.Timer thread runs TrackerTask every accessTimeMS.
// isBanned() looks the counter up (or creates it) under synchronized (numRecentAccesses) and increments the
// AtomicInteger after the lock is released (DoSTracker.java:64-72); the task, under the same lock, removes every
// counter at or below the limit and subtracts the limit from the others (lines 94-111).
// The tracker allows 1 access per period, keeps up to 100 sources and has no load adjustment (maxLoad = null:
// the adjustment reads the real system load average). The task is the "timer" operation: one timer thread.
package com.google.zxing.web

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.TimerTask
import java.util.logging.Logger

@Param(name = "host", gen = IntGen::class, conf = "0:1")
class DoSTrackerTest {
    companion object {
        private val log: Logger = quietDoSTrackerLog()
    }

    private val timer = newCapturingTimer()
    private val tracker = DoSTracker(timer, "test", 1, 60_000L, 100, null)
    private val task: TimerTask = timer.task!!

    /** One access from client [h]; true when the client is over the limit. */
    @Operation fun isBanned(@Param(name = "host") h: Int): Boolean = tracker.isBanned(host(h))

    /** One period ends: the timer thread runs TrackerTask. */
    @Operation(nonParallelGroup = "timer") fun tick() = task.run()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

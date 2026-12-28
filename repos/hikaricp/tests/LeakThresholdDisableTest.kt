// HikariCP 7.1.0 — ProxyLeakTaskFactory.leakDetectionThreshold, see LeakThresholdEnableTest for the accesses.
//
// This class: leak detection is switched OFF (2000 ms -> 0) while a connection is borrowed.
// Sequentially the borrower either schedules a task that fires after 2000 ms or sees "off" (no task).
// ProxyLeakTaskFactory.schedule reads the field twice (ProxyLeakTaskFactory.java:40 and :50): with the write
// in between it schedules a leak task with delay 0, which reports a leak immediately.
package com.zaxxer.hikari.pool

import hunt.RawConnection
import hunt.RecordingScheduler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LeakThresholdDisableTest {
    private val scheduler = RecordingScheduler()                    // never runs a task, remembers its delay
    private val factory = ProxyLeakTaskFactory(2000L, scheduler)    // leak detection is on: 2000 ms
    private val entry = PoolEntry(RawConnection(), null, false, true)

    /** What the housekeeper does with the value an administrator has set through HikariConfigMXBean. */
    @Operation fun setThreshold(ms: Long) = factory.updateLeakDetectionThreshold(ms)

    /** What getConnection() does for a borrowed connection: -1 = no leak task, otherwise the delay of the task in ms. */
    @Operation fun schedule(): Long {
        scheduler.lastDelay = -1L
        val task = factory.schedule(entry)
        return if (task === ProxyLeakTask.NO_LEAK) -1L else scheduler.lastDelay
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(LeakThresholdDisableTest::setThreshold, 0L) }
                    thread { actor(LeakThresholdDisableTest::schedule) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// HikariCP 7.1.0 — ProxyLeakTaskFactory.leakDetectionThreshold is a plain (non-volatile) long field
// (ProxyLeakTaskFactory.java:30). The housekeeper thread writes it every 30 s with the value set through
// HikariConfigMXBean (HikariPool.java:806 -> ProxyLeakTaskFactory.java:45); every getConnection()
// (HikariPool.java:179) reads it twice without any synchronisation: once to decide whether leak detection is on
// (ProxyLeakTaskFactory.java:40) and once more for the delay of the leak task (:50).
//
// This class: leak detection is switched ON (0 -> 2000 ms) while a connection is borrowed.
// Sequentially the borrower either sees "off" (no task) or schedules a task that fires after 2000 ms.
// A task with delay 0 would need the first read to see 2000 and the second, later read to see the old 0.
package com.zaxxer.hikari.pool

import hunt.RawConnection
import hunt.RecordingScheduler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LeakThresholdEnableTest {
    private val scheduler = RecordingScheduler()                    // never runs a task, remembers its delay
    private val factory = ProxyLeakTaskFactory(0L, scheduler)       // leak detection is off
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
                    thread { actor(LeakThresholdEnableTest::setThreshold, 2000L) }
                    thread { actor(LeakThresholdEnableTest::schedule) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

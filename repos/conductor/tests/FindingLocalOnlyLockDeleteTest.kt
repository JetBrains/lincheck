// Conductor 3.33.3 — LocalOnlyLock: a holder releases the lock and then deletes it, as completeWorkflow and
// terminateWorkflow do. A second thread acquires the lock between the release and the delete; the delete removes the
// ReentrantLock that this thread now holds from the cache, and the next acquireLock creates a new one and succeeds.
// Two clients then hold the lock on the same workflow id.
// What classic found in this scenario is the shorter, non-holder variant of the same defect: thread 2 holds the lock,
// thread 1's acquire fails, its release is ignored and its delete still removes thread 2's lock, so thread 1's next
// acquire succeeds (terminateWorkflow ignores the result of its acquireLock and always releases and deletes).
// The holder variant is FindingLocalOnlyLockHolderDeleteTest.
package com.netflix.conductor.core.sync.local

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

@Param(name = "t", gen = ThreadIdGen::class)
class FindingLocalOnlyLockDeleteTest {
    private val lock = freshLocalOnlyLock()

    @Operation fun acquire(@Param(name = "t") t: Int): Boolean = lock.acquireLock(LOCK_ID, 0, TimeUnit.MILLISECONDS)

    @Operation fun release(@Param(name = "t") t: Int) = lock.releaseLock(LOCK_ID)

    @Operation fun delete(@Param(name = "t") t: Int) = lock.deleteLock(LOCK_ID)

    // Thread 1 takes the lock, releases and deletes it (completeWorkflow), then a later decide of the same workflow
    // takes it again. Thread 2 is a concurrent decide that takes the lock and keeps it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            sequentialSpecification = ReentrantLockSpec::class.java
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingLocalOnlyLockDeleteTest::acquire, 1)
                        actor(FindingLocalOnlyLockDeleteTest::release, 1)
                        actor(FindingLocalOnlyLockDeleteTest::delete, 1)
                        actor(FindingLocalOnlyLockDeleteTest::acquire, 1)
                    }
                    thread {
                        actor(FindingLocalOnlyLockDeleteTest::acquire, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Conductor 3.33.3 — LocalOnlyLock, the holder path of F1. Thread 1 takes the lock and, holding it, releases and
// deletes it, as WorkflowExecutorOps.completeWorkflow ends (releaseLock then deleteLock, WorkflowExecutorOps.java:812-813
// at the pinned commit); then it tries to take the lock again (a later decide of the same workflow). Thread 2 tries to
// take the lock once. Nobody releases afterwards, so at the end at most one thread may hold the lock.
// If thread 2 takes the lock between thread 1's release and delete, the delete removes the ReentrantLock thread 2 holds
// from the cache, and thread 1's next acquireLock creates a new one and gets it: "T1=again T2=holds".
// Litmus form (assertion on the outcome) because the release-delete pair is not one atomic step: an operation test
// with a sequential specification cannot express that thread 2 may find the lock taken in the middle of it
// (the first, operation-based version is in out/logs-first/, see RESULT.md).
package com.netflix.conductor.core.sync.local

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs the two threads on a fresh lock and returns what each one ends with. */
fun holderReleaseDeleteRace(): String {
    val lock = freshLocalOnlyLock()
    var first = "unset"
    var second = "unset"
    val t1 = thread {
        first = if (lock.acquireLock(LOCK_ID, 0, TimeUnit.MILLISECONDS)) {
            lock.releaseLock(LOCK_ID)
            lock.deleteLock(LOCK_ID)
            if (lock.acquireLock(LOCK_ID, 0, TimeUnit.MILLISECONDS)) "again" else "refused"
        } else {
            "busy"
        }
    }
    val t2 = thread {
        second = if (lock.acquireLock(LOCK_ID, 0, TimeUnit.MILLISECONDS)) "holds" else "refused"
    }
    t1.join()
    t2.join()
    return "T1=$first T2=$second"
}

/** Two holders of one lock at the end. */
const val TWO_HOLDERS = "T1=again T2=holds"

class FindingLocalOnlyLockHolderDeleteTest {
    @Test fun classic() = Lincheck.runConcurrentTest(5000) {
        val outcome = holderReleaseDeleteRace()
        check(outcome != TWO_HOLDERS) { "two threads hold the lock on one id: $outcome" }
    }

    private fun exploreUnder(model: Model) {
        val all = explore(model, invocations = 3000) { holderReleaseDeleteRace() }
        println(all)
        println(all.stats)
        check(all.failure == null && all.exceptions.isEmpty()) { "the exploration under $model did not complete cleanly" }
        check(TWO_HOLDERS !in all.distinctValues) { "two threads hold the lock on one id under $model" }
    }

    @Test fun sc() = exploreUnder(Model.SC)
    @Test fun jmm() = exploreUnder(Model.JMM)
}

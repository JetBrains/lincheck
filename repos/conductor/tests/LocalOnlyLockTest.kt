// Conductor 3.33.3 — com.netflix.conductor.core.sync.local.LocalOnlyLock: the `local_only` workflow execution lock
// (`conductor.workflow-execution-lock.type=local_only`, the default of server/src/main/resources/application.properties).
// One fair ReentrantLock per lock id in a static Caffeine LoadingCache; releaseLock is synchronized on the cache,
// deleteLock invalidates the cache entry. The Lock interface promises "a re-entrant lock on lockId".
// Package com.netflix.conductor.core.sync.local: the test reaches the package-private cache() (@VisibleForTesting)
// to start every invocation from an empty cache, because the cache is a static field.
// Every scenario thread is its own lock client; the thread id (ThreadIdGen) only feeds the sequential specification,
// the library sees the real Java threads. No init or post part: they would share a Java thread with each other.
// Operations: tryLock without waiting (timeToTry = 0, the lease-less overload: the lease overload schedules a job on
// the class's static thread pool) and release, also by a client that does not hold the lock (ignored by the class).
// deleteLock is left out here on purpose: this test checks the lock without it, the Finding* tests add it.
package com.netflix.conductor.core.sync.local

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Creates a lock over an empty cache: the cache is static and would otherwise keep the previous invocation's locks. */
internal fun freshLocalOnlyLock(): LocalOnlyLock = LocalOnlyLock().also { it.cache().invalidateAll() }

internal const val LOCK_ID = "workflow-1"

@Param(name = "t", gen = ThreadIdGen::class)
class LocalOnlyLockTest {
    private val lock = freshLocalOnlyLock()

    @Operation fun acquire(@Param(name = "t") t: Int): Boolean = lock.acquireLock(LOCK_ID, 0, TimeUnit.MILLISECONDS)

    @Operation fun release(@Param(name = "t") t: Int) = lock.releaseLock(LOCK_ID)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 0
            operationsAfter = 0
            sequentialSpecification = ReentrantLockSpec::class.java
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * A re-entrant lock owned by client `t`. Releasing a lock one does not hold does nothing (LocalOnlyLock ignores the
 * IllegalMonitorStateException, "This matches the behavior of RedisLock implementation"). Deleting is resource
 * cleanup ("Explicitly cleanup lock resources, if releasing it wouldn't do so", Lock.java) and does not change who
 * holds the lock: RedisLock.deleteLock is a no-op.
 */
class ReentrantLockSpec {
    private var owner = -1
    private var holds = 0

    fun acquire(t: Int): Boolean {
        if (owner != -1 && owner != t) return false
        owner = t
        holds++
        return true
    }

    fun release(t: Int) {
        if (owner == t) {
            holds--
            if (holds == 0) owner = -1
        }
    }

    fun delete(t: Int) {}
}

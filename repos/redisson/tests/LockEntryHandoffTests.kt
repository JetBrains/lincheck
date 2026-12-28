// Redisson 4.8.0 — org.redisson.RedissonLockEntry: the in-JVM hand-off between the pub/sub thread that
// delivers a "permit released" / "unlocked" message and an asynchronous waiter of RSemaphore / RLock.
//
// Both sides are library code:
//  - the notifier is SemaphorePubSub.onMessage (SemaphorePubSub.java:40-42) and LockPubSub.onMessage
//    (LockPubSub.java:44-46): `value.tryRunListener(); value.getLatch().release(...)`;
//  - the waiter is the step RedissonSemaphore.acquireAsync (RedissonSemaphore.java:225-231) and
//    RedissonLock.lockAsync (RedissonLock.java:425-437) take after a failed attempt:
//    `if (entry.getLatch().tryAcquire()) retry(); else entry.addListener(retry)`,
//    where RedissonLockEntry.addListener (RedissonLockEntry.java:60-66) queues the listener and re-checks the latch.
//
// The test is in the library's package because onMessage is protected.
package org.redisson.pubsub

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.redisson.RedissonLockEntry
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

/** Gives the test access to the protected SemaphorePubSub.onMessage; the service is not used by it. */
class SemaphoreMessages : SemaphorePubSub(null) {
    fun permitsReleased(entry: RedissonLockEntry, permits: Long) = onMessage(entry, permits)
}

/** Gives the test access to the protected LockPubSub.onMessage; the service is not used by it. */
class LockMessages : LockPubSub(null) {
    fun unlocked(entry: RedissonLockEntry) = onMessage(entry, LockPubSub.UNLOCK_MESSAGE)
}

/** The waiter's listener: in the library it starts the next attempt; here it counts the attempts. */
class Retry(private val retries: AtomicInteger) : Runnable {
    override fun run() { retries.incrementAndGet() }
}

class FindingLockEntryLostWakeupTest {
    private val entry = RedissonLockEntry(CompletableFuture<RedissonLockEntry>())
    private val semaphoreMessages = SemaphoreMessages()
    private val lockMessages = LockMessages()
    private val retries = AtomicInteger()
    private val listener = Retry(retries)

    init {
        // The waiter is subscribed: PublishSubscribe.subscribe calls value.acquire(permits) (PublishSubscribe.java:95).
        entry.acquire()
    }

    /** The waiter's step after a failed attempt to take the permit / the lock. */
    @Operation fun waitForMessage() {
        if (entry.getLatch().tryAcquire()) {
            retries.incrementAndGet()
        } else {
            entry.addListener(listener)
        }
    }

    /** Delivery of the message RSemaphore.release() publishes for one permit. */
    @Operation fun permitReleased() { semaphoreMessages.permitsReleased(entry, 1L) }

    /** Delivery of the message RLock.unlock() publishes. */
    @Operation fun unlocked() { lockMessages.unlocked(entry) }

    /** How many times the waiter was told to try again. */
    @Operation fun retryCount(): Int = retries.get()

    /** Permits left in the entry's latch. */
    @Operation fun latchPermits(): Int = entry.getLatch().availablePermits()

    /** Whether the waiter's listener is still queued (removes it, as the library's timeout tasks do). */
    @Operation fun listenerStillQueued(): Boolean = entry.removeListener(listener)

    // In every sequential order the waiter retries exactly once: either the message finds the listener,
    // or the waiter finds the latch permit the message left.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLockEntryLostWakeupTest::waitForMessage) }
                    thread { actor(FindingLockEntryLostWakeupTest::permitReleased) }
                }
                post {
                    actor(FindingLockEntryLostWakeupTest::retryCount)
                    actor(FindingLockEntryLostWakeupTest::latchPermits)
                    actor(FindingLockEntryLostWakeupTest::listenerStillQueued)
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(FindingLockEntryLostWakeupTest::waitForMessage) }
                    thread { actor(FindingLockEntryLostWakeupTest::unlocked) }
                }
                post {
                    actor(FindingLockEntryLostWakeupTest::retryCount)
                    actor(FindingLockEntryLostWakeupTest::latchPermits)
                    actor(FindingLockEntryLostWakeupTest::listenerStillQueued)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Control for [FindingLockEntryLostWakeupTest]: the same waiter step against a notifier that performs the two
 * statements of SemaphorePubSub.onMessage in the opposite order (latch first, listener second).
 * The notifier here is test code, not the library's; the class shows what the order of the statements decides.
 */
class LockEntryReleaseFirstControlTest {
    private val entry = RedissonLockEntry(CompletableFuture<RedissonLockEntry>())
    private val retries = AtomicInteger()
    private val listener = Retry(retries)

    init {
        entry.acquire()
    }

    @Operation fun waitForMessage() {
        if (entry.getLatch().tryAcquire()) {
            retries.incrementAndGet()
        } else {
            entry.addListener(listener)
        }
    }

    /** SemaphorePubSub.onMessage(entry, 1) with its two statements swapped. */
    @Operation fun permitReleasedLatchFirst() {
        entry.getLatch().release(Math.min(entry.acquired(), 1))
        entry.tryRunListener()
    }

    @Operation fun retryCount(): Int = retries.get()
    @Operation fun latchPermits(): Int = entry.getLatch().availablePermits()
    @Operation fun listenerStillQueued(): Boolean = entry.removeListener(listener)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(LockEntryReleaseFirstControlTest::waitForMessage) }
                    thread { actor(LockEntryReleaseFirstControlTest::permitReleasedLatchFirst) }
                }
                post {
                    actor(LockEntryReleaseFirstControlTest::retryCount)
                    actor(LockEntryReleaseFirstControlTest::latchPermits)
                    actor(LockEntryReleaseFirstControlTest::listenerStillQueued)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

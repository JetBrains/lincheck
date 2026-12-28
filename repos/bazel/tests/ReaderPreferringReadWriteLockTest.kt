// Bazel master @241f456c — ReaderPreferringReadWriteLock (lib/remote, package-private), the read-write lock that
// RemoteRewoundActionSynchronizer creates per action key. A single volatile int `holds` (WRITER = -1, else the
// reader count plus a WRITER_WAITING bit) is updated with VarHandle CASes; writers and blocked readers wait on the
// object's monitor and are woken by notifyAll() from unlockWrite() or from the last reader leaving while a writer
// waits (ReaderPreferringReadWriteLock.java:56-128).
//
// Contract (lines 23-31): "A reader only ever waits for a writer that holds the lock, never for other readers or for
// a waiting writer. A writer waits until the lock is free [...] Writers exclude each other."
// The operations read or update a pair of plain fields under the lock: a torn or stale pair, or a lost update,
// breaks linearizability; a lost wake-up shows as a hang.
// The class uses an unnamed variable (`var _`, line 114; Java 22, a preview feature of Java 21), so the sources are
// compiled with JDK 21 and --enable-preview (JDK_JAVAC_OPTIONS) and the tests run with --enable-preview.
package com.google.devtools.build.lib.remote

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ReaderPreferringReadWriteLockTest {
    private val lock = ReaderPreferringReadWriteLock()
    private var x = 0
    private var y = 0

    /** Reads the pair under the read lock; -1 if the two halves differ. */
    @Operation fun read(): Int {
        lock.lockReadInterruptibly()
        val a = x
        val b = y
        lock.unlockRead()
        return if (a == b) a else -1
    }

    /** Increments both halves under the write lock; returns the new value. */
    @Operation fun write(): Int {
        lock.lockWriteInterruptibly()
        x++
        y++
        val v = x
        lock.unlockWrite()
        return v
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two readers and a writer: the writer records itself as waiting while a reader holds the lock, a second
            // reader is admitted past it, and the last reader to leave must wake the writer.
            addCustomScenario {
                parallel {
                    thread { actor(ReaderPreferringReadWriteLockTest::read) }
                    thread { actor(ReaderPreferringReadWriteLockTest::write) }
                    thread { actor(ReaderPreferringReadWriteLockTest::read) }
                }
                post { actor(ReaderPreferringReadWriteLockTest::read) }
            }
            // Two writers and a reader: writers exclude each other, a writer's unlock wakes the other.
            addCustomScenario {
                parallel {
                    thread { actor(ReaderPreferringReadWriteLockTest::write) }
                    thread { actor(ReaderPreferringReadWriteLockTest::write) }
                    thread { actor(ReaderPreferringReadWriteLockTest::read) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Reader preference: reader R1 holds the read lock until reader R2 has got and released it, while writer W waits.
 * A lock that queued R2 behind the waiting W would deadlock (R1 waits for R2, R2 for W, W for R1); this is exactly the
 * property RemoteRewoundActionSynchronizer's deadlock-freedom proof relies on (RemoteRewoundActionSynchronizer.java:96-99).
 */
fun readerPassesWaitingWriter(): String {
    val lock = ReaderPreferringReadWriteLock()
    val r2Done = java.util.concurrent.CountDownLatch(1)
    val r1 = kotlin.concurrent.thread {
        lock.lockReadInterruptibly()
        r2Done.await()
        lock.unlockRead()
    }
    val w = kotlin.concurrent.thread {
        lock.lockWriteInterruptibly()
        lock.unlockWrite()
    }
    val r2 = kotlin.concurrent.thread {
        lock.lockReadInterruptibly()
        lock.unlockRead()
        r2Done.countDown()
    }
    r1.join(); w.join(); r2.join()
    // The lock must be free again: a leftover reader count or writer bit would block this forever.
    lock.lockWriteInterruptibly()
    lock.unlockWrite()
    return "free"
}

class ReaderPreferenceLitmusTest {
    private fun exploreAll(model: Model) {
        val e = explore(model, invocations = 1000) { readerPassesWaitingWriter() }
        println("== outcomes under $model")
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty() && e.distinctValues == setOf("free")) {
            "unexpected outcome under $model: ${e.distinctValues}, exceptions ${e.exceptions}"
        }
        // The logged run asserted values.size >= 1000 and failed on that alone: the budget of 1000 invocations also
        // counts inconsistent executions (777 and 782 of 999 were consistent, every one "free", no failure).
        check(e.exhausted || e.values.size >= 500) { "exploration stopped early under $model" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(300) { readerPassesWaitingWriter() }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)
}

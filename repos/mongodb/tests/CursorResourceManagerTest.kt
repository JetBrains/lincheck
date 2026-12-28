// MongoDB Java driver 5.17.0 — com.mongodb.internal.operation.CursorResourceManager (@ThreadSafe, package-private):
// the state machine IDLE / OPERATION_IN_PROGRESS / CLOSE_PENDING / CLOSED behind the batch cursors, guarded by a
// ReentrantLock with a volatile `state` (CursorResourceManager.java:56-58, :142-196).
//
// Contract (class Javadoc, :40-53): the deferred close action "is totally ordered with other operations ...
// despite the method close() being called concurrently with those operations"; doClose (:198-202) "is never
// executed concurrently with either itself or other operations demarcated by tryStartOperation()/endOperation()";
// the close method "is allowed to release resources 'eventually'".
// Cursor operations themselves are not thread-safe (a second concurrent operation throws IllegalStateException,
// :150-151), so they run in one thread (group "user"); close() may run in any thread.
// The number of doClose calls is read only after all threads finished, because close() may defer it.
package com.mongodb.internal.operation

import com.mongodb.MongoNamespace
import com.mongodb.internal.binding.ReferenceCounted
import com.mongodb.internal.connection.Connection
import com.mongodb.internal.connection.OperationContext
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// Created once: the name validation reads a static HashSet<Character>; the manager only stores the reference.
private val NAMESPACE = MongoNamespace("db", "coll")

/** Records doClose calls and whether one of them overlapped a cursor operation. No server cursor, no connections. */
private class RecordingCursorResourceManager :
    CursorResourceManager<ReferenceCounted, ReferenceCounted>(NAMESPACE, null, null, null) {
    val closes = AtomicInteger()
    val inOperation = AtomicBoolean()
    val overlaps = AtomicInteger()

    override fun markAsPinned(connectionToPin: ReferenceCounted, pinningMode: Connection.PinningMode) {}

    override fun doClose(operationContext: OperationContext?) {
        closes.incrementAndGet()
        if (inOperation.get()) overlaps.incrementAndGet()
    }
}

class CursorResourceManagerTest {
    private val manager = RecordingCursorResourceManager()

    /** One cursor operation (e.g. next()): "closed" if the cursor is no longer operable. */
    @Operation(nonParallelGroup = "user")
    fun operation(): String {
        if (!manager.tryStartOperation()) return "closed"
        manager.inOperation.set(true)
        manager.inOperation.set(false)
        manager.endOperation(null)
        return "done"
    }

    @Operation fun close() = manager.close(null)

    /** Number of doClose calls and of overlaps with an operation; read after all threads finished. */
    @Operation fun closes(): String = "closes=${manager.closes.get()} overlaps=${manager.overlaps.get()}"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // close() during and between operations
            addCustomScenario {
                parallel {
                    thread {
                        actor(CursorResourceManagerTest::operation)
                        actor(CursorResourceManagerTest::operation)
                    }
                    thread { actor(CursorResourceManagerTest::close) }
                }
                post { actor(CursorResourceManagerTest::closes) }
            }
            // two concurrent close() calls, one of them after an operation of the same thread
            addCustomScenario {
                parallel {
                    thread {
                        actor(CursorResourceManagerTest::operation)
                        actor(CursorResourceManagerTest::close)
                    }
                    thread { actor(CursorResourceManagerTest::close) }
                }
                post {
                    actor(CursorResourceManagerTest::operation)
                    actor(CursorResourceManagerTest::closes)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// The smallest close-during-operation scenario for the experimental checker, which runs out of time on the two
// scenarios above (lock-heavy code, defect L26). Same contract and harness.
class CursorResourceManagerCloseTest {
    private val manager = RecordingCursorResourceManager()

    @Operation(nonParallelGroup = "user")
    fun operation(): String {
        if (!manager.tryStartOperation()) return "closed"
        manager.inOperation.set(true)
        manager.inOperation.set(false)
        manager.endOperation(null)
        return "done"
    }

    @Operation fun close() = manager.close(null)

    /** Read after all threads finished. */
    @Operation fun closes(): String = "closes=${manager.closes.get()} overlaps=${manager.overlaps.get()}"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(CursorResourceManagerCloseTest::operation) }
                    thread { actor(CursorResourceManagerCloseTest::close) }
                }
                post { actor(CursorResourceManagerCloseTest::closes) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

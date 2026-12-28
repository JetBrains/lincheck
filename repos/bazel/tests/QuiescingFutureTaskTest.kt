// Bazel master @241f456c — QuiescingFutureTask / AbstractQuiescingFuture (lib/concurrent): a Guava AbstractFuture
// that counts in-flight subtasks with a VarHandle getAndAdd on a volatile int (AbstractQuiescingFuture.java:173-191),
// records the first exception with setException() and later ones in a ConcurrentLinkedQueue created lazily with
// getAcquire + compareAndSet (lines 223-233), and runs getValue() or doneWithError() once the count drops to zero
// (handleQuiescence, lines 199-220). QuiescingFutureTask.run() arranges the subtasks on its first call (a CAS of
// `state` from INITIAL to STARTED) and handles quiescence on its second (QuiescingFutureTask.java:76-89).
//
// Contract: "complete when the tasks quiesce or an error occurs" (AbstractQuiescingFuture.java:31-33); getValue is
// "Called after the final decrement [...] Not called if there were any errors" (lines 116-122); doneWithError is
// "Called if there was an error, after all the associated tasks complete [...] Receives the primary cause (or null
// if cancelled without an explicit exception) and any secondary causes" (lines 125-133).
// The task arranges three subtasks on a test-owned queue executor; start(mask) sets which of them throw
// IllegalStateException("boom") (bit i = subtask i). getValue() and doneWithError() run on the direct executor.
package com.google.devtools.build.lib.concurrent

import com.google.common.collect.ImmutableList
import com.google.devtools.build.lib.concurrent.safeexecutor.RejectionHandlingRunnable
import com.google.devtools.build.lib.concurrent.safeexecutor.SafeExecutor
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.ListenableFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

/** A SafeExecutor that only queues (lock-free, to keep sc/jmm fast); the test runs the queued subtasks itself. */
class QueueExecutor : SafeExecutor {
    private val queue = AtomicReferenceArray<RejectionHandlingRunnable?>(4)
    private val added = AtomicInteger()

    override fun execute(task: RejectionHandlingRunnable) {
        queue.set(added.getAndIncrement(), task)
    }

    override fun <T> addCallback(future: ListenableFuture<T>, callback: FutureCallback<in T>) {
        throw UnsupportedOperationException()
    }

    /** Takes and runs the oldest queued subtask; false if none is queued. */
    fun runOne(): Boolean {
        val n = added.get()
        for (i in 0 until n) {
            val task = queue.getAndSet(i, null)
            if (task != null) {
                task.run()
                return true
            }
        }
        return false
    }
}

class ThreeSubtaskTask(private val subtasks: QueueExecutor) :
    QuiescingFutureTask<String>(SafeExecutor.safeDirectExecutor()) {
    @Volatile var failMask = 0
    val getValueCalls = AtomicInteger()
    val doneWithErrorCalls = AtomicInteger()
    @Volatile var primary: String? = "unset"
    @Volatile var secondaries = -1

    private fun body(i: Int) {
        if (failMask and (1 shl i) != 0) throw IllegalStateException("boom")
    }

    override fun arrangeSubtasks() {
        executeSubtask({ body(0) }, subtasks)
        executeSubtask({ body(1) }, subtasks)
        executeSubtask({ body(2) }, subtasks)
    }

    override fun getValue(): String {
        getValueCalls.incrementAndGet()
        return "v"
    }

    override fun doneWithError(primaryCause: Throwable?, secondaryCauses: ImmutableList<Throwable>) {
        doneWithErrorCalls.incrementAndGet()
        primary = primaryCause?.message
        secondaries = secondaryCauses.size
    }
}

class QuiescingFutureTaskTest {
    private val subtasks = QueueExecutor()
    private val task = ThreeSubtaskTask(subtasks)

    @Operation fun start(failMask: Int) {
        task.failMask = failMask
        task.run()
    }

    @Operation fun runSubtask(): Boolean = subtasks.runOne()

    @Operation fun cancel(): Boolean = task.cancel(false)

    /** Runs the remaining subtasks, then describes the future and the callbacks it made. */
    @Operation fun outcome(): String {
        while (subtasks.runOne()) {}
        val state = when {
            !task.isDone -> "pending"
            task.isCancelled -> "cancelled"
            else -> try {
                "value=" + task.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                "failed=" + e.cause?.message
            }
        }
        return "$state getValue=${task.getValueCalls.get()} doneWithError=${task.doneWithErrorCalls.get()}" +
            " primary=${task.primary} secondaries=${task.secondaries}"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // Two failing subtasks race for the primary cause; the third succeeds.
            addCustomScenario {
                initial { actor(QuiescingFutureTaskTest::start, 3) }
                parallel {
                    thread { actor(QuiescingFutureTaskTest::runSubtask) }
                    thread { actor(QuiescingFutureTaskTest::runSubtask) }
                }
                post { actor(QuiescingFutureTaskTest::outcome) }
            }
            // The primary cause is recorded; two more failures race to create the secondary-cause queue.
            addCustomScenario {
                initial { actor(QuiescingFutureTaskTest::start, 7); actor(QuiescingFutureTaskTest::runSubtask) }
                parallel {
                    thread { actor(QuiescingFutureTaskTest::runSubtask) }
                    thread { actor(QuiescingFutureTaskTest::runSubtask) }
                }
                post { actor(QuiescingFutureTaskTest::outcome) }
            }
            // A third scenario, start(0) || runSubtask(), runSubtask(), was removed after the logged run as a wrong
            // test: runSubtask() sees the subtasks while start() is still queueing them one by one, so
            // "true, then false" is a correct outcome that no sequential order of start() explains.
            // One failure racing with an external cancel().
            addCustomScenario {
                parallel {
                    thread { actor(QuiescingFutureTaskTest::start, 1) }
                    thread { actor(QuiescingFutureTaskTest::runSubtask); actor(QuiescingFutureTaskTest::cancel) }
                }
                post { actor(QuiescingFutureTaskTest::outcome) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

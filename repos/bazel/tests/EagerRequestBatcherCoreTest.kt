// Bazel master @241f456c — EagerRequestBatcher's own coordination, without Guava's response distribution.
// EagerRequestBatcherTest goes through the public factory and Guava's Multiplexer adapter; its sc/jmm runs did not
// finish one scenario in 150 s. This test builds the batcher with its package-private constructor
// (EagerRequestBatcher.java:154-166) and a recording BatchExecutionStrategy whose batch futures are a minimal
// ListenableFuture completed by the test, so every explored step is the batcher's own: the CAS on Buffer.sizeAndRefs,
// the plain slot stores, the CAS of the volatile `state` with its plain-field State objects, rule R2,
// sendIfPossible and onBatchDone (lines 168-285).
// Checked after the scenario (all batches completed): every submitted request was dispatched in exactly one batch,
// and every batch holds 1..maxBatchSize requests. The test's own bookkeeping uses atomics only.
// maxBatchSize = 2, targetConcurrentRequests = 1.
package com.google.devtools.build.lib.concurrent

import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.devtools.build.lib.concurrent.safeexecutor.SafeExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * A batch future completed by the test. The batcher registers exactly one listener per batch future, onBatchDone
 * with Guava's direct executor (EagerRequestBatcher.java:311), so the listener is run directly. Lock-free on purpose:
 * the first version of this test kept its bookkeeping under monitors and its sc/jmm runs did not finish.
 */
class ManualBatchFuture : ListenableFuture<Any?> {
    private val done = Any()
    private val state = AtomicReference<Any?>(null) // null: pending; a Runnable: the listener; `done`: completed

    override fun addListener(listener: Runnable, executor: Executor) {
        if (!state.compareAndSet(null, listener)) listener.run() // already completed
    }

    fun complete() {
        val listener = state.getAndSet(done)
        if (listener is Runnable) listener.run()
    }

    override fun cancel(mayInterruptIfRunning: Boolean) = false
    override fun isCancelled() = false
    override fun isDone(): Boolean = state.get() === done
    override fun get(): Any? = null
    override fun get(timeout: Long, unit: TimeUnit): Any? = null
}

/**
 * Counts the dispatched requests per value; batch futures stay pending until the test completes them.
 * File-private: Kotlin may not expose the package-private RequestBatching.Operation from a public class.
 */
private class RecordingStrategy : RequestBatching.BatchExecutionStrategy<Int, Int> {
    val dispatched = AtomicIntegerArray(8)
    val badBatches = AtomicInteger()
    private val pending = AtomicReferenceArray<ManualBatchFuture?>(8)
    private val count = AtomicInteger()

    override fun executeBatch(
        requests: List<Int>,
        operations: ImmutableList<RequestBatching.Operation<Int, Int>>,
    ): ListenableFuture<*> {
        val n = requests.size
        if (n < 1 || n > 2) badBatches.incrementAndGet()
        for (r in requests) dispatched.incrementAndGet(r)
        val f = ManualBatchFuture()
        pending.set(count.getAndIncrement(), f)
        return f
    }

    override fun handleRejection(operations: ImmutableList<RequestBatching.Operation<Int, Int>>, t: Throwable) {
        throw AssertionError("the direct executor never rejects", t)
    }

    /** Completes every batch dispatched so far (a completion may dispatch the next batch); true if it completed any. */
    fun completePass(): Boolean {
        var any = false
        val n = count.get()
        for (i in 0 until n) {
            val f = pending.getAndSet(i, null)
            if (f != null) {
                f.complete()
                any = true
            }
        }
        return any
    }
}

class EagerRequestBatcherCoreTest {
    private val strategy = RecordingStrategy()
    private val batcher = EagerRequestBatcher(strategy, 2, 1, SafeExecutor.safeDirectExecutor())
    private val submitted = AtomicIntegerArray(8)

    @Operation fun submit(x: Int) {
        submitted.incrementAndGet(x)
        batcher.submit(x)
    }

    @Operation fun completeBatches() {
        strategy.completePass()
    }

    @Validate fun everyRequestDispatchedOnce() {
        while (strategy.completePass()) {}
        for (v in 0 until 8) {
            check(submitted.get(v) == strategy.dispatched.get(v)) {
                "request $v: submitted ${submitted.get(v)} times, dispatched ${strategy.dispatched.get(v)} times"
            }
        }
        check(strategy.badBatches.get() == 0) { "a batch with 0 or more than maxBatchSize = 2 requests" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            // One batch in flight (target reached); two submits buffer while the other thread completes the batch
            // (onBatchDone -> sendIfPossible): the buffer is detached while it is being filled, and filling it to
            // maxBatchSize detaches it by rule R2.
            addCustomScenario {
                initial { actor(EagerRequestBatcherCoreTest::submit, 2) }
                parallel {
                    thread { actor(EagerRequestBatcherCoreTest::submit, 3); actor(EagerRequestBatcherCoreTest::submit, 4) }
                    thread { actor(EagerRequestBatcherCoreTest::completeBatches) }
                }
            }
            // Three concurrent submits into an idle batcher: slot reservation, rule R2 and sendIfPossible race.
            addCustomScenario {
                parallel {
                    thread { actor(EagerRequestBatcherCoreTest::submit, 2); actor(EagerRequestBatcherCoreTest::submit, 3) }
                    thread { actor(EagerRequestBatcherCoreTest::submit, 4) }
                }
            }
            // A batch in flight completes while both threads submit.
            addCustomScenario {
                initial { actor(EagerRequestBatcherCoreTest::submit, 2) }
                parallel {
                    thread { actor(EagerRequestBatcherCoreTest::submit, 3) }
                    thread { actor(EagerRequestBatcherCoreTest::completeBatches); actor(EagerRequestBatcherCoreTest::submit, 4) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

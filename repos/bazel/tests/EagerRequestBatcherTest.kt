// Bazel master @241f456c — EagerRequestBatcher, the lock-free request batcher of lib/concurrent.
// Submitters reserve a slot of the current Buffer with a CAS on its packed size/refcount word
// (EagerRequestBatcher.java:210-224), write the slot with a plain array store, and drop their reference;
// a full buffer (rule R2, lines 187-208) or an idle batcher (sendIfPossible, lines 231-263) swaps in a new
// State with a CAS on the volatile `state` field. State's two fields are plain and the State objects are reused
// across failed CASes. The thread that drops the buffer's last reference dispatches it (copyElements, lines 321-336).
//
// Checked here: every submitted request ends up in exactly one dispatched batch and its future completes with its
// response once the batches in flight have completed ("eagerly dispatches batches as soon as they reach
// maxBatchSize or when the number of active concurrent requests is below targetConcurrentRequests", lines 37-41).
// maxBatchSize = 2 (normal path for slot 0, rule R2 for slot 1), targetConcurrentRequests = 1.
// Built through the public factory with direct executors; the Multiplexer is a fake that records each batch and
// returns a SettableFuture which the test completes in completeBatches() (and in the final validation).
package com.google.devtools.build.lib.concurrent

import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.google.devtools.build.lib.concurrent.safeexecutor.SafeExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Records the batches the batcher dispatches; batch futures stay pending until [completeAll]. */
class RecordingMultiplexer : RequestBatching.Multiplexer<Int, Int> {
    private val lock = Any()
    private val pending = java.util.ArrayList<SettableFuture<List<Int>>>()
    private val pendingRequests = java.util.ArrayList<java.util.ArrayList<Int>>()
    val dispatched = java.util.ArrayList<Int>()

    override fun execute(requests: List<Int>): ListenableFuture<List<Int>> {
        val copy = java.util.ArrayList<Int>(requests) // `requests` is a lazy view over the batch's Operations
        val f = SettableFuture.create<List<Int>>()
        synchronized(lock) {
            dispatched.addAll(copy)
            pending.add(f)
            pendingRequests.add(copy)
        }
        return f
    }

    /** Completes the pending batches (responses = requests), including those their completion dispatches. */
    fun completeAll() {
        // No non-local return out of the inlined synchronized block (it breaks the instrumented class's verification).
        while (true) {
            var f: SettableFuture<List<Int>>? = null
            var responses: List<Int>? = null
            synchronized(lock) {
                if (!pending.isEmpty()) {
                    f = pending.removeAt(0)
                    responses = pendingRequests.removeAt(0)
                }
            }
            val next = f ?: break
            next.set(responses!!)
        }
    }

    fun dispatchedSorted(): String = synchronized(lock) {
        val d = java.util.ArrayList<Int>(dispatched)
        java.util.Collections.sort(d)
        d.toString()
    }
}

@Param(name = "x", gen = IntGen::class, conf = "2:9")
class EagerRequestBatcherTest {
    private val multiplexer = RecordingMultiplexer()
    private val batcher = EagerRequestBatcher.create(
        multiplexer, SafeExecutor.safeDirectExecutor(), 2, 1, SafeExecutor.safeDirectExecutor()
    )
    private val lock = Any()
    private val submittedValues = java.util.ArrayList<Int>()
    private val futures = java.util.ArrayList<ListenableFuture<Int>>()

    @Operation fun submit(@Param(name = "x") x: Int) {
        val f = batcher.submit(x)
        synchronized(lock) {
            submittedValues.add(x)
            futures.add(f)
        }
    }

    @Operation fun completeBatches() = multiplexer.completeAll()

    /** After the scenario: complete every batch in flight; then every request was dispatched once and answered. */
    @Validate fun allDispatchedOnceAndAnswered() {
        multiplexer.completeAll()
        synchronized(lock) {
            val expected = java.util.ArrayList<Int>(submittedValues)
            java.util.Collections.sort(expected)
            val answered = java.util.ArrayList<Int>()
            var undone = 0
            for (f in futures) if (f.isDone) answered.add(f.get()) else undone++
            java.util.Collections.sort(answered)
            val dispatched = multiplexer.dispatchedSorted()
            check(undone == 0 && answered.toString() == expected.toString() && dispatched == expected.toString()) {
                "submitted=$expected answered=$answered undone=$undone dispatched=$dispatched"
            }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // Custom scenarios only, 300 executions each: 6 random scenarios of 1000 executions ran past the
            // 120-second timeout under all three checkers (Guava's listener machinery makes every execution long).
            randomScenarios = 0
            invocationsPerScenario = 300
            // One batch in flight (target reached); two submits buffer while the other thread completes the batch
            // (onBatchDone -> sendIfPossible): the buffer is detached while it is being filled, and filling it to
            // maxBatchSize detaches it by rule R2.
            addCustomScenario {
                initial { actor(EagerRequestBatcherTest::submit, 2) }
                parallel {
                    thread { actor(EagerRequestBatcherTest::submit, 3); actor(EagerRequestBatcherTest::submit, 4) }
                    thread { actor(EagerRequestBatcherTest::completeBatches) }
                }
            }
            // Three concurrent submits into an idle batcher: slot reservation, rule R2 and sendIfPossible race.
            addCustomScenario {
                parallel {
                    thread { actor(EagerRequestBatcherTest::submit, 2); actor(EagerRequestBatcherTest::submit, 3) }
                    thread { actor(EagerRequestBatcherTest::submit, 4) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// ServiceTalk 0.42.68 — DelayedSubscription: request(n)/cancel() racing the hand-off of the real Subscription,
// which is published through a plain field between two CASes of `requested`.
package io.servicetalk.concurrent.api

import io.servicetalk.concurrent.internal.DelayedSubscription
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * The upstream thread hands over the real `Subscription` with `delayedSubscription(..)` ("This method can only be
 * called a single time and subsequent calls will result in cancel() being call on delayedSubscription");
 * the downstream thread calls `request`/`cancel` serially (rule 2.7).
 * `check()` asserts, once the threads are quiescent: the first target received all the demand (or was cancelled
 * if `cancel()` was called), every later target was cancelled and got no demand, and no target saw overlapping calls.
 */
class DelayedSubscriptionTest {
    private val delayed = DelayedSubscription()
    private val targets = ArrayList<RecordingSubscription>()
    private var requestedTotal = 0L
    private var cancelCalled = false

    @Operation(nonParallelGroup = "upstream")
    fun set() {
        val target = RecordingSubscription(targets.size)
        targets.add(target)
        delayed.delayedSubscription(target)
    }

    @Operation(nonParallelGroup = "downstream")
    fun request(n: Int) {
        requestedTotal += n
        delayed.request(n.toLong())
    }

    @Operation(nonParallelGroup = "downstream")
    fun cancel() {
        cancelCalled = true
        delayed.cancel()
    }

    @Operation
    fun check(): String {
        val problems = ArrayList<String>()
        targets.forEach { problems.addAll(it.problems()) }
        targets.firstOrNull()?.let { first ->
            if (cancelCalled) {
                if (first.cancels.get() == 0) problems.add("cancel() was called but S0 was not cancelled")
            } else {
                if (first.cancels.get() != 0) problems.add("S0 cancelled without cancel()")
                if (first.requested.get() != requestedTotal) problems.add("S0 got ${first.requested.get()} demand, expected $requestedTotal")
            }
        }
        targets.drop(1).forEach {
            if (it.cancels.get() == 0) problems.add("later S${it.id} not cancelled")
            if (it.requested.get() != 0L) problems.add("later S${it.id} got demand")
        }
        return verdict(problems) { "requested=$requestedTotal cancel=$cancelCalled $targets" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 400
            addCustomScenario {
                parallel {
                    thread { actor(DelayedSubscriptionTest::set) }
                    thread { actor(DelayedSubscriptionTest::request, 1); actor(DelayedSubscriptionTest::request, 2) }
                }
                post { actor(DelayedSubscriptionTest::check) }
            }
            addCustomScenario {
                initial { actor(DelayedSubscriptionTest::request, 1) }
                parallel {
                    thread { actor(DelayedSubscriptionTest::set) }
                    thread { actor(DelayedSubscriptionTest::request, 1); actor(DelayedSubscriptionTest::cancel) }
                }
                post { actor(DelayedSubscriptionTest::set); actor(DelayedSubscriptionTest::check) }
            }
        }
    }

    private fun warmUp() {
        DelayedSubscription().apply { request(1); delayedSubscription(RecordingSubscription(0)); request(1); cancel() }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

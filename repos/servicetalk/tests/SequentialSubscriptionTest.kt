// ServiceTalk 0.42.68 — SequentialSubscription (rewritten in 0.42.68, apple/servicetalk#3677):
// demand transfer and cancellation across switchTo() calls that overlap request(n) and cancel().
package io.servicetalk.concurrent.api

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Two roles, as in `OnErrorResumePublisher`/`RedoPublisher`: the downstream subscriber calls `request`/`cancel`
 * (serially, rule 2.7); the upstream subscriber thread calls `switchTo` and `itemReceived` (serially, rule 1.3).
 * `emit()` plays the current source: it emits an item only when that source has received unmet demand.
 *
 * Demand may legitimately reach a source later than `request(n)` returns (the drain can be owned by the other
 * thread), so the operations return nothing and `check()` in the post part asserts the documented invariants once
 * the threads are quiescent:
 * - "any pending requested items, i.e. items requested via request(long) and not received via itemReceived(), will
 *   be requested from the next Subscription": the current source got `requested - items emitted by earlier sources`;
 * - "If this Subscription is cancelled, then the current Subscription and any Subscription that becomes current
 *   later via switchTo(Subscription) will be cancelled", and no source is cancelled without `cancel()`;
 * - no source sees overlapping calls or an invalid `request(n)`.
 */
class SequentialSubscriptionTest {
    private val sources = ArrayList<RecordingSubscription>().apply { add(RecordingSubscription(0)) }
    private val subscription = SequentialSubscription(sources[0])
    private var requestedTotal = 0L
    private var cancelCalled = false

    @Operation(nonParallelGroup = "downstream")
    fun request(n: Int) {
        requestedTotal += n
        subscription.request(n.toLong())
    }

    @Operation(nonParallelGroup = "downstream")
    fun cancel() {
        cancelCalled = true
        subscription.cancel()
    }

    @Operation(nonParallelGroup = "upstream")
    fun switchTo() {
        val next = RecordingSubscription(sources.size)
        sources.add(next)
        subscription.switchTo(next)
    }

    @Operation(nonParallelGroup = "upstream")
    fun emit() {
        val current = sources[sources.size - 1]
        if (current.cancels.get() == 0 && current.emitted < current.requested.get()) {
            current.emitted++
            subscription.itemReceived()
        }
    }

    @Operation
    fun check(): String {
        val problems = ArrayList<String>()
        sources.forEach { problems.addAll(it.problems()) }
        val current = sources[sources.size - 1]
        if (cancelCalled) {
            if (current.cancels.get() == 0) problems.add("cancel() was called but the current S${current.id} was not cancelled")
        } else {
            sources.filter { it.cancels.get() != 0 }.forEach { problems.add("S${it.id} cancelled without cancel()") }
            val pending = requestedTotal - sources.subList(0, sources.size - 1).sumOf { it.emitted }
            if (current.requested.get() != pending) {
                problems.add("current S${current.id} got ${current.requested.get()} demand, expected $pending")
            }
        }
        return verdict(problems) { "requested=$requestedTotal cancel=$cancelCalled $sources" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // Two overlapping switches while the downstream thread's request(n) drains.
            addCustomScenario {
                initial { actor(SequentialSubscriptionTest::request, 1) }
                parallel {
                    thread { actor(SequentialSubscriptionTest::request, 1) }
                    thread { actor(SequentialSubscriptionTest::switchTo); actor(SequentialSubscriptionTest::switchTo) }
                }
                post { actor(SequentialSubscriptionTest::check) }
            }
            // cancel() racing a switch drain (the switchDrainer hand-off).
            addCustomScenario {
                initial { actor(SequentialSubscriptionTest::request, 2) }
                parallel {
                    thread { actor(SequentialSubscriptionTest::cancel) }
                    thread { actor(SequentialSubscriptionTest::emit); actor(SequentialSubscriptionTest::switchTo) }
                }
                post { actor(SequentialSubscriptionTest::check) }
            }
            // Items received before a switch must not be requested again from the next source.
            addCustomScenario {
                parallel {
                    thread { actor(SequentialSubscriptionTest::request, 2) }
                    thread { actor(SequentialSubscriptionTest::emit); actor(SequentialSubscriptionTest::switchTo) }
                }
                post { actor(SequentialSubscriptionTest::emit); actor(SequentialSubscriptionTest::switchTo); actor(SequentialSubscriptionTest::check) }
            }
        }
    }

    // Loads and links the classes (and their lambdas) before the checker runs.
    private fun warmUp() {
        SequentialSubscription(RecordingSubscription(0)).apply {
            request(1); switchTo(RecordingSubscription(1)); itemReceived(); cancel()
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

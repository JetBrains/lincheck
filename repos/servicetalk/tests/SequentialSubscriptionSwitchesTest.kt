// ServiceTalk 0.42.68 — SequentialSubscription, two more scenarios: cancel() racing two switches (the second
// replaces the first before a drain picks it up), and an item received between two switches while request(n) drains.
// Same operations and post-part invariants as SequentialSubscriptionTest.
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
class SequentialSubscriptionSwitchesTest {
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
            // cancel() racing two switches; the second may replace the first before a drain picks it up.
            addCustomScenario {
                initial { actor(SequentialSubscriptionSwitchesTest::request, 1) }
                parallel {
                    thread { actor(SequentialSubscriptionSwitchesTest::request, 1); actor(SequentialSubscriptionSwitchesTest::cancel) }
                    thread { actor(SequentialSubscriptionSwitchesTest::switchTo); actor(SequentialSubscriptionSwitchesTest::switchTo) }
                }
                post { actor(SequentialSubscriptionSwitchesTest::check) }
            }
            // An item of the first replacement is received between two switches while request(n) drains.
            addCustomScenario {
                initial { actor(SequentialSubscriptionSwitchesTest::request, 2) }
                parallel {
                    thread { actor(SequentialSubscriptionSwitchesTest::request, 1) }
                    thread { actor(SequentialSubscriptionSwitchesTest::switchTo); actor(SequentialSubscriptionSwitchesTest::emit); actor(SequentialSubscriptionSwitchesTest::switchTo) }
                }
                post { actor(SequentialSubscriptionSwitchesTest::check) }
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

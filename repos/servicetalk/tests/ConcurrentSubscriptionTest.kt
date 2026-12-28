// ServiceTalk 0.42.68 — ConcurrentSubscription: a re-entrant drain lock keyed by thread id that serializes
// concurrent request(n)/cancel() calls on the wrapped Subscription and parks the demand of losing callers.
package io.servicetalk.concurrent.api

import io.servicetalk.concurrent.internal.ConcurrentSubscription
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * "This class prevents concurrent invocation of Subscription methods and preserves the Reactive Streams, 2.7 rule
 * when there is a possibility of concurrency"; `wrap`: "make it thread safe when concurrent access may exists
 * between request(long) and cancel()". Any thread may call any operation.
 * `check()` asserts, once the threads are quiescent: no overlapping calls reached the wrapped Subscription, and it
 * received exactly the requested demand, or was cancelled if `cancel()` was called.
 */
class ConcurrentSubscriptionTest {
    private val target = RecordingSubscription(0)
    private val subscription = ConcurrentSubscription.wrap(target)
    private val requestedTotal = AtomicLong()
    @Volatile private var cancelCalled = false

    @Operation
    fun request(n: Int) {
        requestedTotal.addAndGet(n.toLong())
        subscription.request(n.toLong())
    }

    @Operation
    fun cancel() {
        cancelCalled = true
        subscription.cancel()
    }

    @Operation
    fun check(): String {
        val problems = ArrayList(target.problems())
        if (cancelCalled) {
            if (target.cancels.get() == 0) problems.add("cancel() was called but the target was not cancelled")
        } else {
            if (target.cancels.get() != 0) problems.add("target cancelled without cancel()")
            if (target.requested.get() != requestedTotal.get()) {
                problems.add("target got ${target.requested.get()} demand, expected ${requestedTotal.get()}")
            }
        }
        return verdict(problems) { "requested=${requestedTotal.get()} cancel=$cancelCalled $target" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            addCustomScenario {
                parallel {
                    thread { actor(ConcurrentSubscriptionTest::request, 1); actor(ConcurrentSubscriptionTest::request, 2) }
                    thread { actor(ConcurrentSubscriptionTest::request, 4) }
                }
                post { actor(ConcurrentSubscriptionTest::request, 8); actor(ConcurrentSubscriptionTest::check) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ConcurrentSubscriptionTest::request, 1) }
                    thread { actor(ConcurrentSubscriptionTest::request, 2); actor(ConcurrentSubscriptionTest::cancel) }
                }
                post { actor(ConcurrentSubscriptionTest::request, 4); actor(ConcurrentSubscriptionTest::check) }
            }
        }
    }

    private fun warmUp() {
        ConcurrentSubscription.wrap(RecordingSubscription(0)).apply { request(1); cancel() }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

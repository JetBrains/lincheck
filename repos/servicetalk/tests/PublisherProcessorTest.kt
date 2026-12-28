// ServiceTalk 0.42.68 — the Publisher processor of Processors.newPublisherProcessor(..): producers call
// onNext/onComplete (concurrently, as the Javadoc allows) while the subscriber requests and cancels; signals are
// buffered in a JCTools MPSC chunked queue and drained under the processor's emitting lock.
package io.servicetalk.concurrent.api

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * `Processors.newPublisherProcessor`: "provides all the expected API guarantees when used as a PublisherSource but
 * does not expect the same guarantees when used as a PublisherSource.Subscriber. As an example, users ... can call
 * any of the PublisherSource.Subscriber methods concurrently and/or multiple times."
 * The processor is the package-private class behind `newPublisherProcessor(4)` (a buffer of 4 items; the scenarios
 * never hold more), subscribed with `handleSubscribe` to skip the AsyncContext wrapping of `subscribe`.
 *
 * `check(pushed)` asserts, once the threads are quiescent: signals were serial, every producer's items arrived once
 * and in its order (producer = value / 10), `min(requested, pushed)` items arrived unless cancelled, and the
 * terminal arrived exactly when it was signalled and all items were requested.
 */
class PublisherProcessorTest {
    private val subscriber = RecordingSubscriber()
    private val processor = PublisherProcessor<Int>(PublisherProcessorSignalHolders.fixedSize(4))
    private var requestedTotal = 0L
    private var cancelCalled = false
    private var completeCalled = false

    init {
        processor.handleSubscribe(subscriber)
    }

    @Operation
    fun onNext(x: Int) = processor.onNext(x)

    @Operation
    fun onComplete() {
        completeCalled = true
        processor.onComplete()
    }

    @Operation(nonParallelGroup = "subscriber")
    fun request(n: Int) {
        requestedTotal += n
        subscriber.subscription!!.request(n.toLong())
    }

    @Operation(nonParallelGroup = "subscriber")
    fun cancel() {
        cancelCalled = true
        subscriber.subscription!!.cancel()
    }

    @Operation
    fun check(pushed: Int): String {
        val problems = ArrayList(subscriber.problems)
        val next = HashMap<Int, Int>()
        for (v in subscriber.items) {
            val producer = v / 10
            val expected = next[producer] ?: (producer * 10 + 1)
            if (v != expected) problems.add("item $v where $expected was due")
            next[producer] = v + 1
        }
        val due = minOf(requestedTotal, pushed.toLong())
        val count = subscriber.items.size.toLong()
        if (cancelCalled) {
            if (count > due) problems.add("$count items delivered, at most $due requested")
            if (subscriber.terminal != null && !(completeCalled && count == pushed.toLong())) problems.add("early terminal")
        } else {
            if (count != due) problems.add("$count items delivered, expected $due")
            val terminalDue = completeCalled && requestedTotal >= pushed
            if (terminalDue && subscriber.terminal != "complete") problems.add("onComplete not delivered")
            if (!terminalDue && subscriber.terminal != null) problems.add("terminal delivered too early")
        }
        return verdict(problems) { "requested=$requestedTotal cancel=$cancelCalled complete=$completeCalled $subscriber" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            // Producer and subscriber race for the emitting lock.
            addCustomScenario {
                parallel {
                    thread { actor(PublisherProcessorTest::onNext, 1); actor(PublisherProcessorTest::onNext, 2) }
                    thread { actor(PublisherProcessorTest::request, 1); actor(PublisherProcessorTest::request, 1) }
                }
                post { actor(PublisherProcessorTest::onComplete); actor(PublisherProcessorTest::check, 2) }
            }
            // Two concurrent producers (allowed by the Javadoc), demand requested up front.
            addCustomScenario {
                initial { actor(PublisherProcessorTest::request, 2) }
                parallel {
                    thread { actor(PublisherProcessorTest::onNext, 1) }
                    thread { actor(PublisherProcessorTest::onNext, 11) }
                }
                post { actor(PublisherProcessorTest::onComplete); actor(PublisherProcessorTest::check, 2) }
            }
        }
    }

    private fun warmUp() {
        val s = RecordingSubscriber()
        PublisherProcessor<Int>(PublisherProcessorSignalHolders.fixedSize(4)).apply {
            handleSubscribe(s); onNext(1); s.subscription!!.request(1); onNext(2); onComplete(); s.subscription!!.cancel()
        }
    }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

// comet-ml/opik@25d8c05d — AsyncUtils.usingClickHouseFuture never closes the response when the cancel lands while the
// chain is being subscribed: the v2 client's future has been created (the query is sent) but nobody ever handles it.
//
// Promise (AsyncUtils.java:65-68): "closes that response exactly once, whatever happens to the subscriber", and for a
// response that arrives after a cancellation (lines 81-82): "Suppressing the cancel keeps the future able to accept the
// value, and the discard handler closes it when it turns up."
//
// Mechanism (reactor-core 3.8.5): Mono.fromFuture(supplier, true) calls the supplier at subscription (Mono.java:681),
// so the query is started. usingWhen's ResourceSubscriber.onSubscribe passes its subscription downstream first and
// requests the future's Mono only afterwards (MonoUsingWhen.java:220-224). A cancel in between reaches
// MonoCompletionStageSubscription.cancel(), which only sets `cancelled` (MonoCompletionStage.java:149-150, the future
// is not cancelled: suppressCancel); request() then returns at once (lines 137-139) and never registers
// future.handle(this) (line 145). The answer is then handed to nobody: neither usingWhen's cleanup nor the discard
// handler (which runs inside that handler, lines 96-101) ever sees it, and the response, with its pooled connection,
// is never closed: the leak of OPIK-8576 that the method exists to prevent.
//
// classic(), sc(), jmm(): thread 1 subscribes, thread 2 cancels through the subscription the subscriber published (a
// timeout or a failing sibling cancelling from another thread); afterwards the query answers. Every order of the two
// operations closes the response once (cancel before subscribe is a no-op; cancel after subscribe is the discard path).
// zipWithFailedSibling(), cancelInOnSubscribe(): the same window reached without a second thread; they PASS when the
// leak reproduces and print HUNT_SEQUENTIAL lines.
package com.comet.opik.utils

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.reactivestreams.Subscription
import reactor.core.CoreSubscriber
import reactor.core.publisher.Mono
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import java.util.function.Supplier

class FindingUsingClickHouseFutureLeakTest {
    init { ReactorWarmUp.ensure() }

    private val q = Query()

    @Operation fun subscribe() = q.subscribe()
    @Operation fun cancel() = q.cancel()
    @Operation fun complete(): Boolean = q.complete()
    @Operation fun closes(): Int = q.closes.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(FindingUsingClickHouseFutureLeakTest::subscribe) }
                    thread { actor(FindingUsingClickHouseFutureLeakTest::cancel) }
                }
                post {
                    actor(FindingUsingClickHouseFutureLeakTest::complete)
                    actor(FindingUsingClickHouseFutureLeakTest::closes)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * Mono.zip subscribes its sources in a loop (MonoZip.java:219); a first source that fails at once cancels the
     * others before they are subscribed (line 516). The ClickHouse query is still subscribed, so it is sent, and its
     * zip inner cancels the subscription in onSubscribe: the response is never closed.
     */
    @Test fun zipWithFailedSibling() {
        val closes = AtomicInteger()
        val future = CompletableFuture<CountingResponse>()
        val sent = AtomicBoolean()
        val query = AsyncUtils.usingClickHouseFuture(
            Supplier { sent.set(true); future }, Function<CountingResponse, Int> { 1 })
        val result = Mono.zip(Mono.error<Int>(IllegalStateException("validation failed")), query)
            .map { it.t1 + it.t2 }
            .onErrorResume { Mono.just(-1) }
            .block()
        val handlers = future.numberOfDependents
        val accepted = future.complete(CountingResponse(closes))
        println("HUNT_SEQUENTIAL zip: result=$result querySent=${sent.get()} handlersOnFuture=$handlers " +
            "responseAccepted=$accepted closes=${closes.get()}")
        check(sent.get() && accepted && closes.get() == 0) { "the leak did not reproduce" }
        println("HUNT_SEQUENTIAL zip: leak confirmed, the response is never closed")
    }

    /** A subscriber that cancels inside onSubscribe: the query is sent and the response is never closed. */
    @Test fun cancelInOnSubscribe() {
        val closes = AtomicInteger()
        val future = CompletableFuture<CountingResponse>()
        val sent = AtomicBoolean()
        val query = AsyncUtils.usingClickHouseFuture(
            Supplier { sent.set(true); future }, Function<CountingResponse, Int> { 1 })
        query.subscribe(object : CoreSubscriber<Int> {
            override fun onSubscribe(s: Subscription) = s.cancel()
            override fun onNext(t: Int) {}
            override fun onError(t: Throwable) {}
            override fun onComplete() {}
        })
        val handlers = future.numberOfDependents
        val accepted = future.complete(CountingResponse(closes))
        println("HUNT_SEQUENTIAL onSubscribe-cancel: querySent=${sent.get()} handlersOnFuture=$handlers " +
            "responseAccepted=$accepted closes=${closes.get()}")
        check(sent.get() && accepted && closes.get() == 0) { "the leak did not reproduce" }
        println("HUNT_SEQUENTIAL onSubscribe-cancel: leak confirmed, the response is never closed")
    }
}

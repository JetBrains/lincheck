// comet-ml/opik@25d8c05d — com.comet.opik.utils.AsyncUtils.usingClickHouseFuture(futureSupplier, consume), the wrapper
// every ClickHouse v2 client call of the backend goes through (JsonEachRowBulkInsert, CipxSpendBlockDAO,
// DatasetItemVersionDAO). Javadoc (AsyncUtils.java:65-68): "Runs consume over a ClickHouse v2 client response and
// closes that response exactly once, whatever happens to the subscriber." It is
//   Mono.usingWhen(Mono.fromFuture(futureSupplier, true).doOnDiscard(AutoCloseable.class, closeQuietly),
//                  response -> Mono.fromCallable(consume).subscribeOn(immediate), response -> closeQuietly)
// (lines 118-123): a response that arrives after a cancellation is closed by the discard handler (lines 81-85), one
// that arrived before by usingWhen's cleanup (lines 86-87). reactor-core 3.8.5 (the version redisson 4.8.0 brings).
//
// This class checks the cases where the subscription is established before the cancel or the answer races it; the
// cancel that lands while the chain is still being subscribed is FindingUsingClickHouseFutureLeakTest.
// The test class run sequentially is the specification: closes() is 1 in every order once complete() ran.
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import java.util.function.Supplier

/** A ClickHouse v2 response: counts its close() calls. */
class CountingResponse(private val closes: AtomicInteger) : AutoCloseable {
    override fun close() { closes.incrementAndGet() }
}

/**
 * A downstream subscriber that requests everything and publishes its subscription, so that another thread can cancel
 * it, as a timeout, a zip whose other source failed, or a client that went away does.
 */
class CancellableSubscriber : CoreSubscriber<Int> {
    @Volatile var subscription: Subscription? = null
    @Volatile var signal: String = "none"
    override fun onSubscribe(s: Subscription) { subscription = s; s.request(Long.MAX_VALUE) }
    override fun onNext(t: Int) { signal = "next:$t" }
    override fun onError(t: Throwable) { signal = "error" }
    override fun onComplete() { if (signal == "none") signal = "complete" }
}

/** One query: the future the v2 client would return, the wrapped Mono, its subscriber and the close count. */
class Query {
    val closes = AtomicInteger()
    val future = CompletableFuture<CountingResponse>()
    val mono: Mono<Int> = AsyncUtils.usingClickHouseFuture(
        Supplier { future }, Function<CountingResponse, Int> { 1 })
    val subscriber = CancellableSubscriber()

    fun subscribe() = mono.subscribe(subscriber)
    fun cancel() { subscriber.subscription?.cancel() }
    fun complete(): Boolean = future.complete(CountingResponse(closes))
}

object ReactorWarmUp {
    init {
        // Every path once before a checker is attached: class loading and reactor's static initialisers.
        Query().apply { subscribe(); complete(); cancel() }
        Query().apply { subscribe(); cancel(); complete() }
        Query().apply { cancel(); subscribe(); complete() }
        Query().apply { complete(); subscribe() }
        val q = Query()
        Mono.zip(Mono.error<Int>(IllegalStateException("warm-up")), q.mono).map { it.t1 + it.t2 }
            .subscribe(CancellableSubscriber())
        q.complete()
    }

    fun ensure() {}
}

class UsingClickHouseFutureTest {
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
            // Subscribed; the response arrives while the subscriber cancels: closed by the discard handler or by
            // usingWhen's cancel/complete path, exactly once.
            addCustomScenario {
                initial { actor(UsingClickHouseFutureTest::subscribe) }
                parallel {
                    thread { actor(UsingClickHouseFutureTest::complete) }
                    thread { actor(UsingClickHouseFutureTest::cancel) }
                }
                post { actor(UsingClickHouseFutureTest::closes) }
            }
            // The response arrives while the chain is being subscribed; the subscriber cancels afterwards.
            addCustomScenario {
                parallel {
                    thread { actor(UsingClickHouseFutureTest::subscribe) }
                    thread { actor(UsingClickHouseFutureTest::complete) }
                }
                post { actor(UsingClickHouseFutureTest::cancel); actor(UsingClickHouseFutureTest::closes) }
            }
            // Subscribed; the response arrives, and two cancels race it.
            addCustomScenario {
                initial { actor(UsingClickHouseFutureTest::subscribe) }
                parallel {
                    thread { actor(UsingClickHouseFutureTest::cancel); actor(UsingClickHouseFutureTest::closes) }
                    thread { actor(UsingClickHouseFutureTest::complete); actor(UsingClickHouseFutureTest::cancel) }
                }
                post { actor(UsingClickHouseFutureTest::closes) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

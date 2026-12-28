// comet-ml/opik@25d8c05d — com.comet.opik.infrastructure.llm.DelegatingHttpClient.recoverAsync(future, recovery), the
// retry-once helper of the LLM HTTP client decorators (InterceptingHttpClient retries a 401/403 with a fresh token
// through it). It returns a new CompletableFuture `result` and keeps the call in flight in an AtomicReference:
// cancelling `result` cancels inFlight.get() (DelegatingHttpClient.java:65-69); a failure of the first future runs the
// recovery unless the result is already done (lines 70-84), stores the second future in inFlight and re-checks
// result.isCancelled() to catch a cancel that raced the store (lines 85-90), then forwards the second outcome (91-97).
//
// Javadoc (lines 55-59): "The outcome of future, or when it fails, the outcome of the future recovery returns for the
// failure; a recovery that throws fails the result with that exception. Cancelling the result cancels whichever of the
// two futures is in flight, so the call behind it is cancelled as it would be without the decorator."
//
// Checked after every run (@Validate) against that contract, not against a sequential order: the completion of the
// first future and its callback (the recovery) are two steps, and a cancel between them legitimately skips the retry
// (line 75), an outcome no order of atomic "fail first" and "cancel" operations gives. The first version of this test
// used the test class as the sequential specification and failed on exactly that (WRONG-TEST, logs kept in
// out/logs/wrong-test/).
package com.comet.opik.infrastructure.llm

import dev.langchain4j.http.client.HttpRequest
import dev.langchain4j.http.client.SuccessfulHttpResponse
import dev.langchain4j.http.client.sse.ServerSentEventListener
import dev.langchain4j.http.client.sse.ServerSentEventParser
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

/** A transport that is never called: recoverAsync is static and only needs a subclass to be reached. */
class UnusedHttpClient : dev.langchain4j.http.client.HttpClient {
    override fun execute(request: HttpRequest): SuccessfulHttpResponse = throw UnsupportedOperationException()
    override fun execute(request: HttpRequest, parser: ServerSentEventParser, listener: ServerSentEventListener) =
        throw UnsupportedOperationException()
}

/** Opens the protected static helper to the test. */
class RecoverAsyncAccess : DelegatingHttpClient(UnusedHttpClient()) {
    fun recover(
        future: CompletableFuture<SuccessfulHttpResponse>,
        recovery: Function<Throwable, CompletableFuture<SuccessfulHttpResponse>>,
    ): CompletableFuture<SuccessfulHttpResponse> = recoverAsync(future, recovery)
}

class RecoverAsyncTest {
    private val first = CompletableFuture<SuccessfulHttpResponse>()
    private val second = CompletableFuture<SuccessfulHttpResponse>()
    private val recoveries = AtomicInteger()
    private val ok1 = SuccessfulHttpResponse.builder().statusCode(200).body("first").build()
    private val ok2 = SuccessfulHttpResponse.builder().statusCode(200).body("second").build()
    private val failure1 = IllegalStateException("401 first")
    private val failure2 = IllegalStateException("second failed")
    private val result = RecoverAsyncAccess().recover(first, Function { recoveries.incrementAndGet(); second })

    @Operation fun failFirst() { first.completeExceptionally(failure1) }
    @Operation fun succeedFirst() { first.complete(ok1) }
    @Operation fun succeedSecond() { second.complete(ok2) }
    @Operation fun failSecond() { second.completeExceptionally(failure2) }
    @Operation fun cancel() { result.cancel(true) }

    @Validate fun contract() {
        val r = describe(result)
        val f1 = describe(first)
        val f2 = describe(second)
        val n = recoveries.get()
        val state = "result=$r first=$f1 second=$f2 recoveries=$n"
        check(n <= 1) { "recovery ran twice: $state" }
        check(n == 0 || f1 == "failed:401 first") { "recovery without a failure of the first call: $state" }
        if (r == "cancelled") {
            // "Cancelling the result cancels whichever of the two futures is in flight"
            check(f1 != "pending") { "first call left in flight: $state" }
            check(n == 0 || f2 != "pending") { "second call left in flight: $state" }
        } else {
            // "The outcome of future, or when it fails, the outcome of the future recovery returns"
            val expected = when (f1) {
                "pending" -> "pending"
                "ok:first" -> "ok:first"
                else -> f2
            }
            check(r == expected && (f1 != "failed:401 first" || n == 1)) { "wrong outcome: $state" }
        }
    }

    private fun describe(f: CompletableFuture<SuccessfulHttpResponse>): String = when {
        !f.isDone -> "pending"
        f.isCancelled -> "cancelled"
        f.isCompletedExceptionally -> "failed:" + f.handle { _, t -> rootMessage(t) }.join()
        else -> "ok:" + f.join().body()
    }

    private fun rootMessage(t: Throwable?): String {
        var c = t
        while (c is java.util.concurrent.CompletionException && c.cause != null) c = c.cause
        return c?.message ?: "null"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The first call fails while the caller cancels: the cancel lands before, during or after the recovery
            // stores the second future (lines 80-89); the second call must end cancelled whenever it was started.
            addCustomScenario {
                parallel {
                    thread { actor(RecoverAsyncTest::failFirst) }
                    thread { actor(RecoverAsyncTest::cancel) }
                }
            }
            // As above, and the second call answers concurrently.
            addCustomScenario {
                parallel {
                    thread { actor(RecoverAsyncTest::failFirst); actor(RecoverAsyncTest::succeedSecond) }
                    thread { actor(RecoverAsyncTest::cancel) }
                }
            }
            // The second call is in flight; its answer races the cancel.
            addCustomScenario {
                initial { actor(RecoverAsyncTest::failFirst) }
                parallel {
                    thread { actor(RecoverAsyncTest::succeedSecond) }
                    thread { actor(RecoverAsyncTest::cancel) }
                }
            }
            // The second call fails while the first one fails: the recovery may get an already failed future.
            addCustomScenario {
                parallel {
                    thread { actor(RecoverAsyncTest::failFirst) }
                    thread { actor(RecoverAsyncTest::failSecond); actor(RecoverAsyncTest::cancel) }
                }
            }
            // The first call succeeds while the caller cancels: no recovery.
            addCustomScenario {
                parallel {
                    thread { actor(RecoverAsyncTest::succeedFirst) }
                    thread { actor(RecoverAsyncTest::cancel) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

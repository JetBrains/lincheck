// Retrofit 3.0.0, adapter-rxjava — retrofit2.adapter.rxjava.CallArbiter: the CAS state machine (an AtomicInteger
// with WAITING / REQUESTED / HAS_RESPONSE / TERMINATED) that hands the one response of a Call to an RxJava 1
// subscriber exactly once, whichever comes first: the subscriber's request(n) or the Call's emitResponse
// (CallEnqueueOnSubscribe.java: emitResponse runs on the OkHttp callback thread, request on the subscriber's).
package retrofit2.adapter.rxjava

import okhttp3.Request
import okio.Timeout
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RecordingSubscriber : rx.Subscriber<Response<String>>() {
    val next = AtomicInteger()
    override fun onNext(t: Response<String>) { next.incrementAndGet() }
    override fun onCompleted() {}
    override fun onError(e: Throwable) { throw AssertionError("onError", e) }
}

/** The arbiter only calls cancel() on its Call. */
class CancelOnlyCall : Call<String> {
    val canceled = AtomicBoolean()
    override fun cancel() { canceled.set(true) }
    override fun isCanceled(): Boolean = canceled.get()
    override fun execute(): Response<String> = throw UnsupportedOperationException()
    override fun enqueue(callback: Callback<String>) = throw UnsupportedOperationException()
    override fun isExecuted(): Boolean = throw UnsupportedOperationException()
    override fun clone(): Call<String> = throw UnsupportedOperationException()
    override fun request(): Request = throw UnsupportedOperationException()
    override fun timeout(): Timeout = throw UnsupportedOperationException()
}

object ArbiterFixture {
    val response: Response<String> = Response.success("body")
}

class CallArbiterTest {
    private val subscriber = RecordingSubscriber()
    private val arbiter = CallArbiter(CancelOnlyCall(), subscriber)
    private val response = ArbiterFixture.response

    @Operation fun request() = arbiter.request(1)

    /** A Call delivers one response; a second emitResponse is an AssertionError in the arbiter, in any order. */
    @Operation(nonParallelGroup = "call") fun emitResponse(): String = try {
        arbiter.emitResponse(response); "emitted"
    } catch (e: AssertionError) {
        "AssertionError"
    }

    @Operation fun delivered(): Int = subscriber.next.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(CallArbiterTest::request) }
                    thread { actor(CallArbiterTest::emitResponse) }
                }
                post { actor(CallArbiterTest::delivered) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

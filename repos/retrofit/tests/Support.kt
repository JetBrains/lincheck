// Retrofit 3.0.0 — shared fixtures of the tests in package retrofit2 (OkHttpCall, RequestFactory and
// Retrofit.loadServiceMethod are package-private). Everything here is built once, outside the checked
// executions, when JUnit constructs the test class; the tests only read it.
package retrofit2

import okhttp3.Request
import okhttp3.ResponseBody
import okio.Timeout
import retrofit2.http.GET
import java.io.IOException
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

interface TestService {
    /** A valid service method. */
    @GET("/") fun good(): Call<ResponseBody>

    /** No HTTP method annotation: every attempt to parse it throws IllegalArgumentException. */
    fun bad(): Call<ResponseBody>
}

/**
 * A thread-safe stand-in for an OkHttp call: it records cancel/execute and never touches the network.
 * `execute()` ends with IOException("Canceled") when it was canceled first and IOException("done") otherwise,
 * so OkHttpCall never needs a real response; `enqueue()` reports "Canceled" at once when it was canceled first
 * and otherwise never completes.
 */
class FakeRawCall(private val request: Request) : okhttp3.Call {
    private val canceled = AtomicBoolean()
    private val executed = AtomicBoolean()

    override fun request(): Request = request
    override fun execute(): okhttp3.Response {
        if (!executed.compareAndSet(false, true)) throw AssertionError("raw call executed twice")
        throw IOException(if (canceled.get()) "Canceled" else "done")
    }
    override fun enqueue(responseCallback: okhttp3.Callback) {
        if (!executed.compareAndSet(false, true)) throw AssertionError("raw call executed twice")
        if (canceled.get()) responseCallback.onFailure(this, IOException("Canceled"))
    }
    override fun cancel() { canceled.set(true) }
    override fun isExecuted(): Boolean = executed.get()
    override fun isCanceled(): Boolean = canceled.get()
    override fun timeout(): Timeout = Timeout.NONE
    override fun clone(): okhttp3.Call = FakeRawCall(request)
}

class FakeCallFactory : okhttp3.Call.Factory {
    val created = AtomicInteger()
    @Volatile var last: FakeRawCall? = null
    override fun newCall(request: Request): okhttp3.Call {
        created.incrementAndGet()
        return FakeRawCall(request).also { last = it }
    }
}

object Fixture {
    /** Never used by the checked executions directly: they build their own Retrofit from it (fresh cache). */
    val base: Retrofit = Retrofit.Builder().baseUrl("http://localhost/").callFactory(FakeCallFactory()).build()
    val good: Method = TestService::class.java.getMethod("good")
    val bad: Method = TestService::class.java.getMethod("bad")
    private val requestFactory = RequestFactory.parseAnnotations(base, TestService::class.java, good)
    private val converter: Converter<ResponseBody, ResponseBody> = Converter { it }
    private val instance: Any = Any()

    /** A new OkHttpCall of `good()`, as HttpServiceMethod.invoke builds it, with the given raw call factory. */
    fun newOkHttpCall(factory: okhttp3.Call.Factory): Call<ResponseBody> =
        OkHttpCall(requestFactory, instance, arrayOf(), factory, converter)

    init {
        // Warm up: load every class of the parse path and fill the JDK's reflection caches of both methods.
        base.loadServiceMethod(TestService::class.java, good)
        try {
            base.loadServiceMethod(TestService::class.java, bad)
        } catch (expected: IllegalArgumentException) {
        }
        good.hashCode(); bad.hashCode()
        requestFactory.create(instance, arrayOf())
    }
}

// Retrofit 3.0.0 — retrofit2.OkHttpCall, the Call that every service method returns on the JVM: a one-shot
// `executed` flag and a lazily created raw OkHttp call, both under `synchronized (this)`, and a volatile
// `canceled` flag read outside the lock. cancel() sets the flag and then looks for the raw call; execute() and
// enqueue() create the raw call and then look at the flag, so a cancel must reach the raw call either way.
// The raw call comes from a fake okhttp3.Call.Factory (Support.kt).
package retrofit2

import okhttp3.ResponseBody
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

class OkHttpCallTest {
    private val factory = FakeCallFactory()
    private val call: Call<ResponseBody> = Fixture.newOkHttpCall(factory)
    private val callbackResult = AtomicReference("none")
    private val callback = object : Callback<ResponseBody> {
        override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
            callbackResult.set("response")
        }
        override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
            callbackResult.set(t.message ?: "failure")
        }
    }

    @Operation fun execute(): String = try {
        call.execute(); "response"
    } catch (e: IOException) {
        e.message ?: "IOException"
    } catch (e: IllegalStateException) {
        "Already executed"
    }

    @Operation fun enqueue(): String = try {
        call.enqueue(callback); "enqueued"
    } catch (e: IllegalStateException) {
        "Already executed"
    }

    @Operation fun cancel() = call.cancel()
    @Operation fun isCanceled(): Boolean = call.isCanceled
    @Operation fun isExecuted(): Boolean = call.isExecuted
    @Operation fun request(): String = call.request().method
    @Operation fun callbackResult(): String = callbackResult.get()
    @Operation fun rawCalls(): Int = factory.created.get()

    /** Call.cancel(): "if the call has not yet been executed it never will be" — the raw call must see it. */
    @Validate fun cancelReachesRawCall() {
        val raw = factory.last ?: return
        if (call.isCanceled && raw.isExecuted()) {
            check(raw.isCanceled()) { "the call was canceled, but its raw call ran and was never canceled" }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The two races of the cancel protocol, always checked (the random scenarios may miss them).
            addCustomScenario {
                parallel {
                    thread { actor(OkHttpCallTest::cancel) }
                    thread { actor(OkHttpCallTest::execute) }
                }
                post { actor(OkHttpCallTest::isCanceled) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(OkHttpCallTest::cancel) }
                    thread { actor(OkHttpCallTest::enqueue) }
                }
                post { actor(OkHttpCallTest::callbackResult) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

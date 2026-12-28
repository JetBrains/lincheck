// okhttp-jvm 5.5.1 — okhttp3.internal.connection.RealCall.cancel(): two threads cancel the same call and the
// call's EventListener receives two `canceled` events.
//
// RealCall.kt:168-177:  if (canceled) return; canceled = true; ...; eventListener.canceled(this)
// `canceled` is a @Volatile Boolean (line 124): a check-then-act, not an atomic test-and-set.
//
// Contract: EventListener.canceled, EventListener.kt:432: "This is invoked at most once, even if [Call.cancel] is
// invoked multiple times." RealCall.cancel KDoc, RealCall.kt:164: "This method is safe to be called concurrently,
// but provides limited guarantees". The listener is attached with the public Call.addEventListener.
//
// The client, the request and the call are built by setUp(), the initial part of the scenario, not by the
// constructor: when the object under test references an object created before the run (Shared.client), the
// checker misses the race (tool gap G1 in RESULT.md, tests/ToolGapPreRunReferenceTest.kt cases A and G).
import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRealCallCancelTwiceTest {
    private var call: Call? = null
    private var listener: CanceledCounter? = null

    @Operation fun setUp() {
        val client = OkHttpClient.Builder().connectionSpecs(listOf(ConnectionSpec.CLEARTEXT)).build()
        val c = client.newCall(Request.Builder().url("http://a.test/").build())
        val l = CanceledCounter()
        c.addEventListener(l)
        listener = l
        call = c
    }

    @Operation fun cancel() = call!!.cancel()
    @Operation fun isCanceled(): Boolean = call!!.isCanceled()
    @Operation fun canceledEvents(): Int = listener!!.count.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(FindingRealCallCancelTwiceTest::setUp) }
                parallel {
                    thread { actor(FindingRealCallCancelTwiceTest::cancel) }
                    thread { actor(FindingRealCallCancelTwiceTest::cancel) }
                }
                post { actor(FindingRealCallCancelTwiceTest::isCanceled); actor(FindingRealCallCancelTwiceTest::canceledEvents) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { Shared.touch() }
    }
}

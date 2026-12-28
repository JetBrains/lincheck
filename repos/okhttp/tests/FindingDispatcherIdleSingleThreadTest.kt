// Verifier's single-thread reproduction of F1 (okhttp-jvm 5.5.1, okhttp3.Dispatcher): the idle callback runs while a
// call is running. One thread and two GET calls; no Lincheck in plain(), the same code under the classic checker in
// classic().
//
// The dispatcher runs one call at a time (maxRequests = 1, or maxRequestsPerHost = 1 with both calls to one host).
// The executor only records the submitted calls; the test thread runs the first one itself, the way an executor thread
// would: AsyncCall.run (RealCall.kt:577-608) runs the interceptor chain (an application interceptor answers 200 without
// a network), calls onResponse, and ends with Dispatcher.finished (RealCall.kt:605). The idle callback records how many
// calls are running when it is invoked.
//
// Contract, Dispatcher.kt:82-84: "A callback to be invoked each time the dispatcher becomes idle (when the number of
// running calls returns to zero)." Expected: one callback, after the second call, seeing 0 running calls.
import java.io.IOException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.jetbrains.lincheck.Lincheck
import org.junit.Test

class IdleRun(val seen: List<Int>, val text: String)

fun idleCallbackRun(perHostLimit: Boolean): IdleRun {
    val executor = RecordingExecutor()
    val dispatcher = Dispatcher(executor)
    if (perHostLimit) dispatcher.maxRequestsPerHost = 1 else dispatcher.maxRequests = 1
    val seen = ArrayList<Int>()
    dispatcher.idleCallback = Runnable { seen.add(dispatcher.runningCallsCount()) }
    val failures = ArrayList<String>()
    val client = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .addInterceptor(
            Interceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
            },
        )
        .build()
    val callback = object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            failures.add(e.toString())
        }

        override fun onResponse(call: Call, response: Response) {
            response.close()
        }
    }
    val secondHost = if (perHostLimit) "a.test" else "b.test"
    val get1 = Request.Builder().url("http://a.test/1").get().build()
    val get2 = Request.Builder().url("http://$secondHost/2").get().build()
    client.newCall(get1).enqueue(callback)
    client.newCall(get2).enqueue(callback)
    val config = if (perHostLimit) "maxRequestsPerHost=1, GET a.test + GET a.test" else "maxRequests=1, GET a.test + GET b.test"
    val s0 = "after 2 enqueues: running=${dispatcher.runningCallsCount()} queued=${dispatcher.queuedCallsCount()} " +
        "submitted=${executor.calls.size}"
    executor.calls.poll()!!.run()
    val s1 = "after call 1 ran: idleCallbacks(running seen)=$seen running=${dispatcher.runningCallsCount()} " +
        "queued=${dispatcher.queuedCallsCount()} submitted=${executor.calls.size}"
    executor.calls.poll()!!.run()
    val s2 = "after call 2 ran: idleCallbacks(running seen)=$seen running=${dispatcher.runningCallsCount()} failures=$failures"
    return IdleRun(seen.toList(), "[$config] $s0 | $s1 | $s2")
}

class FindingDispatcherIdleSingleThreadTest {
    @Test fun plain() {
        val runs = listOf(idleCallbackRun(perHostLimit = false), idleCallbackRun(perHostLimit = true))
        runs.forEach { println("RUN ${it.text}") }
        check(runs.all { it.seen == listOf(0) }) { "idle callback ran while a call was running: ${runs.map { it.seen }}" }
    }

    @Test fun classic() {
        val warmUp = idleCallbackRun(perHostLimit = false) // loads and initialises every class outside Lincheck
        println("WARM-UP ${warmUp.text}")
        Lincheck.runConcurrentTest(10) {
            val r = idleCallbackRun(perHostLimit = false)
            check(r.seen == listOf(0)) { "idle callback ran while a call was running: ${r.text}" }
        }
    }
}

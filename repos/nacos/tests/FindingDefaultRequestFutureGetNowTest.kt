// nacos-api 3.3.1 — DefaultRequestFuture, without blocking: get(0) skips both wait loops and goes straight to the
// final check `if (isDone) return response;` (DefaultRequestFuture.java:163-164), the same check that ends every
// get(timeout) of GrpcConnection.request() (the blocking get() variant, FindingDefaultRequestFutureTest, timed out
// under all three checkers; see ToolGapWaitInOperationTest).
// setResponse() writes the volatile isDone flag first and the plain response field after it (lines 91-92).
import com.alibaba.nacos.api.remote.DefaultRequestFuture
import com.alibaba.nacos.api.remote.response.HealthCheckResponse
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeoutException

class FindingDefaultRequestFutureGetNowTest {
    private val response = HealthCheckResponse().also { it.requestId = "r1" }
    private val future = DefaultRequestFuture("conn-1", "req-1")

    /** The gRPC thread receives the client's ack and completes the future. */
    @Operation fun setResponse() = future.setResponse(response)

    /** The requesting thread asks for the response without waiting: the response if done, else a timeout. */
    @Operation fun getNow(): String =
        try {
            future.get(0L)?.requestId ?: "null"
        } catch (e: TimeoutException) {
            "timeout"
        }

    // Sequentially getNow() returns "timeout" (before setResponse) or "r1" (after it), never "null".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDefaultRequestFutureGetNowTest::setResponse) }
                    thread { actor(FindingDefaultRequestFutureGetNowTest::getNow) }
                }
                post { actor(FindingDefaultRequestFutureGetNowTest::getNow) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the classes (Response, ResponseCode, TimeoutException) once, outside the model checker.
        init {
            val f = DefaultRequestFuture("c", "r")
            check(try { f.get(0L); false } catch (e: TimeoutException) { true })
            f.setResponse(HealthCheckResponse().also { it.requestId = "x" })
            check(f.get(0L)?.requestId == "x")
        }
    }
}

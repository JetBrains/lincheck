// nacos-api 3.3.1 — DefaultRequestFuture (the server's future for a push request that waits for the client's ack:
// GrpcConnection.request() -> get(timeout); RpcAckCallbackSynchronizer.ackNotify() -> setResponse()).
// setResponse() writes the volatile isDone flag first and the plain response field after it
// (DefaultRequestFuture.java:91-92); get() returns the response as soon as it sees isDone (lines 135-141), so it can
// return null for a future that is completed with a response.
import com.alibaba.nacos.api.remote.DefaultRequestFuture
import com.alibaba.nacos.api.remote.response.HealthCheckResponse
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDefaultRequestFutureTest {
    private val response = HealthCheckResponse().also { it.requestId = "r1" }
    private val future = DefaultRequestFuture("conn-1", "req-1")

    /** The gRPC thread receives the client's ack and completes the future. */
    @Operation fun setResponse() = future.setResponse(response)

    /** The requesting thread waits for the response (no timeout). */
    @Operation fun get(): String = future.get()?.requestId ?: "null"

    // Sequentially get() always returns "r1": it returns only after setResponse().
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDefaultRequestFutureTest::setResponse) }
                    thread { actor(FindingDefaultRequestFutureTest::get) }
                }
                post { actor(FindingDefaultRequestFutureTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the classes (Response, ResponseCode) once, outside the model checker.
        init {
            val f = DefaultRequestFuture("c", "r")
            f.setResponse(HealthCheckResponse().also { it.requestId = "x" })
            check(f.get()?.requestId == "x" && f.get(0L)?.requestId == "x")
        }
    }
}

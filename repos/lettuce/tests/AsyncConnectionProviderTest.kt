// Lettuce 7.9.0 — AsyncConnectionProvider (cluster and master/replica connection cache): one key, one connection
// whose future the test completes; close(key), close() and the completion race. Random scenarios.
import io.lettuce.core.internal.AsyncConnectionProvider
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class AsyncConnectionProviderTest {
    private val connection = TestConnection()
    private val factory = PendingConnectionFactory()
    private val provider = AsyncConnectionProvider<String, TestConnection, CompletableFuture<TestConnection>>(factory)

    @Operation fun connect(): String = outcome { provider.getConnection("k"); "ok" }
    @Operation fun complete(): Boolean = factory.pending.complete(connection)
    @Operation fun closeKey(): String = outcome { provider.close("k"); "ok" }
    @Operation fun closeAll(): String = outcome { provider.close(); "ok" }
    @Operation fun closes(): Int = connection.closes.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

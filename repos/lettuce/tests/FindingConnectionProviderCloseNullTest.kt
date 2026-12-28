// Lettuce 7.9.0 — AsyncConnectionProvider.Sync marks itself complete (phase CAS) before it stores the connection.
// close(key) in that window sees "complete", passes the still-null connection to AsyncCloseable::closeAsync and
// throws NullPointerException; the connection, already removed from the map, is never closed.
import io.lettuce.core.internal.AsyncConnectionProvider
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class FindingConnectionProviderCloseNullTest {
    private val connection = TestConnection()
    private val factory = PendingConnectionFactory()
    private val provider = AsyncConnectionProvider<String, TestConnection, CompletableFuture<TestConnection>>(factory)

    @Operation fun connect(): String = outcome { provider.getConnection("k"); "ok" }
    @Operation fun complete(): Boolean = factory.pending.complete(connection)
    @Operation fun closeKey(): String = outcome { provider.close("k"); "ok" }
    @Operation fun closes(): Int = connection.closes.get()

    // A pending connection; the connect future completes while another thread closes the key.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingConnectionProviderCloseNullTest::connect) }
                parallel {
                    thread { actor(FindingConnectionProviderCloseNullTest::complete) }
                    thread { actor(FindingConnectionProviderCloseNullTest::closeKey) }
                }
                post { actor(FindingConnectionProviderCloseNullTest::closes) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Lettuce 7.9.0 — the same window as FindingConnectionProviderCloseNullTest, through forEach(Consumer), the path of
// PooledClusterConnectionProvider.flushCommands/setAutoFlushCommands and of the NullPointerException reported
// upstream in redis/lettuce#1301 and #1331: forEach hands the action a null connection.
import io.lettuce.core.internal.AsyncConnectionProvider
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

/** Stand-in for `StatefulConnection::flushCommands`; remembers whether it was handed null. */
class FlushAction : Consumer<TestConnection?> {
    var sawNull = false
    override fun accept(c: TestConnection?) {
        if (c == null) sawNull = true
    }
}

class FindingConnectionProviderForEachNullTest {
    private val connection = TestConnection()
    private val factory = PendingConnectionFactory()
    private val provider = AsyncConnectionProvider<String, TestConnection, CompletableFuture<TestConnection>>(factory)

    @Operation fun connect(): String = outcome { provider.getConnection("k"); "ok" }
    @Operation fun complete(): Boolean = factory.pending.complete(connection)
    @Operation fun flushAll(): String {
        val action = FlushAction()
        provider.forEach(action)
        return if (action.sawNull) "action got null" else "ok"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingConnectionProviderForEachNullTest::connect) }
                parallel {
                    thread { actor(FindingConnectionProviderForEachNullTest::complete) }
                    thread { actor(FindingConnectionProviderForEachNullTest::flushAll) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Lettuce 7.9.0 — BoundedAsyncPool with a factory that completes synchronously; maxTotal = 1, maxIdle = 1, minIdle = 0.
// acquire/release against the object and idle counts. Random scenarios.
import io.lettuce.core.support.AsyncObjectFactory
import io.lettuce.core.support.BoundedAsyncPool
import io.lettuce.core.support.BoundedPoolConfig
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue

class PooledThing

class SyncFactory : AsyncObjectFactory<PooledThing> {
    override fun create(): CompletableFuture<PooledThing> = CompletableFuture.completedFuture(PooledThing())
    override fun destroy(o: PooledThing): CompletableFuture<Void> = CompletableFuture.completedFuture<Void>(null)
    override fun validate(o: PooledThing): CompletableFuture<Boolean> = CompletableFuture.completedFuture(true)
}

fun newPool(): BoundedAsyncPool<PooledThing> =
    BoundedAsyncPool(SyncFactory(), BoundedPoolConfig.builder().maxTotal(1).maxIdle(1).minIdle(0).build())

class BoundedAsyncPoolTest {
    private val pool = newPool()
    private val held = ConcurrentLinkedQueue<PooledThing>()

    @Operation fun acquire(): String {
        val f = pool.acquire()
        if (f.isCompletedExceptionally) return "exhausted"
        held.add(f.getNow(null))
        return "ok"
    }
    @Operation fun release(): String {
        val o = held.poll() ?: return "none"
        return if (pool.release(o).isCompletedExceptionally) "failed" else "released"
    }
    @Operation fun objectCount(): Int = pool.objectCount
    @Operation fun idle(): Int = pool.idle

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

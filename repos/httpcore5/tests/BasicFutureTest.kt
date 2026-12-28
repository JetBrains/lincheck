// httpcore5 5.5 — org.apache.hc.core5.concurrent.BasicFuture: completed / failed / cancel (under a ReentrantLock)
// against the lock-free isDone / isCancelled (volatile reads) and get() of a completed future.
import org.apache.hc.core5.concurrent.BasicFuture
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

class BasicFutureTest {
    private val f = BasicFuture<Int>(null)

    @Operation fun complete(): Boolean = f.completed(2)
    @Operation fun fail(): Boolean = f.failed(IllegalStateException("x"))
    @Operation fun cancel(): Boolean = f.cancel()
    @Operation fun isDone(): Boolean = f.isDone
    @Operation fun isCancelled(): Boolean = f.isCancelled

    /** The outcome get() reports, asked only once the future is done (get() would block otherwise). */
    @Operation fun outcome(): String =
        if (!f.isDone) "pending"
        else try { "value ${f.get()}" } catch (e: CancellationException) { "cancelled" } catch (e: ExecutionException) { "failed" }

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

    companion object {
        init {
            for (i in 0..2) {
                val warmUp = BasicFutureTest()
                warmUp.isDone(); warmUp.outcome()
                when (i) { 0 -> warmUp.complete(); 1 -> warmUp.fail(); else -> warmUp.cancel() }
                warmUp.isCancelled(); warmUp.outcome()
            }
        }
    }
}

// Signal-Android @a012ce59 — core-util-jvm org.signal.core.util.concurrent.SettableFuture:
// completion under the object's monitor, listeners kept in a list and notified outside the monitor.
// get() blocks and is left out (GUIDE-RUN3 §6: a blocking operation hangs the sequential check).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.signal.core.util.concurrent.ListenableFuture
import org.signal.core.util.concurrent.SettableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException

/** Records what a listener was told: the value on success, -1 on failure. */
class RecordingFutureListener(private val log: MutableList<Int>) : ListenableFuture.Listener<Int> {
    override fun onSuccess(result: Int) { log.add(result) }
    override fun onFailure(e: ExecutionException) { log.add(-1) }
}

@Param(name = "v", gen = IntGen::class, conf = "1:2")
class SettableFutureTest {
    private val future = SettableFuture<Int>()
    private val log = CopyOnWriteArrayList<Int>()
    private val listener = RecordingFutureListener(log)

    @Operation fun set(@Param(name = "v") v: Int): Boolean = future.set(v)
    @Operation fun setException(): Boolean = future.setException(IllegalStateException("failed"))
    @Operation fun cancel(): Boolean = future.cancel(false)
    @Operation fun addListener() = future.addListener(listener)
    @Operation fun isDone(): Boolean = future.isDone()
    @Operation fun isCancelled(): Boolean = future.isCancelled()
    @Operation fun notified(): List<Int> = ArrayList(log)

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
        // Loads SettableFuture, its LinkedList and the listener once, outside the model checker.
        init {
            val warm = SettableFutureTest()
            warm.addListener()
            check(warm.set(1) && warm.notified() == listOf(1))
            warm.addListener()
            check(warm.notified() == listOf(1, 1) && !warm.setException() && !warm.cancel())
        }
    }
}

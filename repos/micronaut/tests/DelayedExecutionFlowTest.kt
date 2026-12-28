// Micronaut core 4.10.37 — io.micronaut.core.execution.DelayedExecutionFlowImpl (through DelayedExecutionFlow.create()):
// a completer and a subscriber race on each step's volatile `output` and `next` fields ("set mine, then look at
// yours", Step.atomicSetOutput / Step.atomicSetNext), with a synchronized deconfliction path when both see each
// other. Every callback must run exactly once, with the mapped value, whichever thread runs it.
// Roles: steps are added by one thread (the plain `tail` field), completion happens on another.
// complete() and tryComplete() share the "completer" group: complete() is "Single-threaded version that does not
// allow completing twice" (DelayedExecutionFlowImpl.java:69-70).
// The first version also had peek() = tryCompleteValue() in the subscriber group: WRONG-TEST, removed. It failed under
// all three checkers with seen(): [20] followed by peek(): null in the same thread, which is the normal order of a
// callback stage: the OnComplete step runs the callback (DelayedExecutionFlowImpl.java:410) before work() publishes the
// step's output (:59), just as a CompletableFuture returned by thenAccept completes only after its action has run.
import io.micronaut.core.execution.DelayedExecutionFlow
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.BiConsumer
import java.util.function.Function

class TimesTen : Function<Int, Int> {
    override fun apply(x: Int): Int = x * 10
}

/** Callback values in the order they were delivered (-1 for an empty or failed flow). */
class Recorder {
    private val seen = ArrayList<Int>()
    fun add(v: Int) = synchronized(this) { seen.add(v) }
    fun snapshot(): List<Int> = synchronized(this) { ArrayList(seen) }
}

class RecordingCallback(private val rec: Recorder) : BiConsumer<Int?, Throwable?> {
    override fun accept(v: Int?, e: Throwable?) {
        rec.add(if (e == null && v != null) v else -1)
    }
}

@Param(name = "value", gen = IntGen::class, conf = "2:3")
class DelayedExecutionFlowTest {
    private val flow = DelayedExecutionFlow.create<Int>()
    private val rec = Recorder()

    @Operation(nonParallelGroup = "completer")
    fun tryComplete(@Param(name = "value") v: Int): Boolean = flow.tryComplete(v)

    @Operation(nonParallelGroup = "completer")
    fun complete(@Param(name = "value") v: Int) = flow.complete(v)

    @Operation(nonParallelGroup = "subscriber")
    fun mapAndSubscribe() {
        flow.map(TimesTen()).onComplete(RecordingCallback(rec))
    }

    @Operation fun seen(): List<Int> = rec.snapshot()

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

    companion object { init { MicronautWarmUp.ensure() } }
}

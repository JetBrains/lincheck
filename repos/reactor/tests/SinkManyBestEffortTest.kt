// reactor-core 3.8.8 — Sinks.many().multicast().directBestEffort() (reactor.core.publisher.SinkManyBestEffort
// behind the SinkManySerialized guard): one emitting thread against subscribers arriving from other threads.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks

class SinkManyBestEffortTest {
    private val sink = Sinks.many().multicast().directBestEffort<Int>()

    // Reactive Streams rule 1.3: signals are emitted serially, hence one emitter at a time.
    @Operation(nonParallelGroup = "emitter") fun tryEmitNext(x: Int): String = sink.tryEmitNext(x).name
    @Operation(nonParallelGroup = "emitter") fun tryEmitError(): String = sink.tryEmitError(BOOM).name
    @Operation(nonParallelGroup = "emitter") fun tryEmitComplete(): String = sink.tryEmitComplete().name

    /**
     * Subscribes a new subscriber with unbounded demand and returns the terminal signal it has received
     * by the time `subscribe` returns: `active` (none), `error` or `complete`.
     * Sequentially that is the terminal state of the sink at the time of the call.
     */
    @Operation fun subscribe(): String {
        val subscriber = Recorder()
        sink.asFlux().subscribe(subscriber)
        return subscriber.terminal()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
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
        init { ReactorWarmUp.ensure() }
    }
}

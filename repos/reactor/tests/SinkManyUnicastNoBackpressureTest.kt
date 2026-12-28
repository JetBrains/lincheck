// reactor-core 3.8.8 — Sinks.many().unicast().onBackpressureError()
// (reactor.core.publisher.SinkManyUnicastNoBackpressure behind the SinkManySerialized guard):
// one emitting thread against the single subscriber, which subscribes, requests and cancels from another thread.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks

class SinkManyUnicastNoBackpressureTest {
    private val sink = Sinks.many().unicast().onBackpressureError<Int>()
    private val subscriber = Recorder(initialRequest = 0)

    // Reactive Streams rule 1.3: signals are emitted serially, hence one emitter at a time.
    @Operation(nonParallelGroup = "emitter") fun tryEmitNext(x: Int): String = sink.tryEmitNext(x).name
    @Operation(nonParallelGroup = "emitter") fun tryEmitComplete(): String = sink.tryEmitComplete().name
    @Operation(nonParallelGroup = "emitter") fun tryEmitError(): String = sink.tryEmitError(BOOM).name

    // Reactive Streams rule 2.7: a subscriber calls request and cancel serially.
    // Subscribing and requesting are separate steps: "subscribed, no demand yet" is a state of its own
    // (tryEmitNext answers FAIL_OVERFLOW in it).
    @Operation(nonParallelGroup = "subscriber", runOnce = true) fun subscribe() { sink.asFlux().subscribe(subscriber) }
    @Operation(nonParallelGroup = "subscriber") fun request() = subscriber.request(1)
    @Operation(nonParallelGroup = "subscriber") fun cancel() = subscriber.cancel()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 3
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

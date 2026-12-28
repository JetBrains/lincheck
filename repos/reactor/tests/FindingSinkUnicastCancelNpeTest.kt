// reactor-core 3.8.8 — Sinks.many().unicast().onBackpressureError(): tryEmitNext throws a
// NullPointerException when the subscriber cancels while the element is being emitted.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks

class FindingSinkUnicastCancelNpeTest {
    private val sink = Sinks.many().unicast().onBackpressureError<Int>()
    private val subscriber = Recorder(initialRequest = Long.MAX_VALUE)

    @Operation(nonParallelGroup = "emitter") fun tryEmitNext(x: Int): String = sink.tryEmitNext(x).name
    @Operation(nonParallelGroup = "subscriber") fun subscribe() { sink.asFlux().subscribe(subscriber) }
    @Operation(nonParallelGroup = "subscriber") fun cancel() = subscriber.cancel()

    // The subscriber is subscribed with unbounded demand; then one thread emits while the subscriber cancels.
    // tryEmitNext may answer OK (it came first) or FAIL_CANCELLED, nothing else.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSinkUnicastCancelNpeTest::subscribe) }
                parallel {
                    thread { actor(FindingSinkUnicastCancelNpeTest::tryEmitNext, 1) }
                    thread { actor(FindingSinkUnicastCancelNpeTest::cancel) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { ReactorWarmUp.ensure() }
    }
}

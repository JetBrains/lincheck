// reactor-core 3.8.8 — Sinks.many().unicast().onBackpressureError(): tryEmitComplete throws a
// NullPointerException when the subscriber is subscribing at that moment, and the subscriber is never terminated.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks

class FindingSinkUnicastSubscribeNpeTest {
    private val sink = Sinks.many().unicast().onBackpressureError<Int>()
    private val subscriber = Recorder(initialRequest = 0)

    @Operation(nonParallelGroup = "emitter") fun tryEmitComplete(): String = sink.tryEmitComplete().name
    @Operation(nonParallelGroup = "subscriber") fun subscribe() { sink.asFlux().subscribe(subscriber) }

    /** What the subscriber has received. */
    @Operation(nonParallelGroup = "subscriber") fun received(): String = subscriber.log()

    // One thread completes the sink while the subscriber subscribes.
    // tryEmitComplete may answer FAIL_ZERO_SUBSCRIBER (it came first; nothing is delivered)
    // or OK (the subscriber receives onComplete), nothing else.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSinkUnicastSubscribeNpeTest::tryEmitComplete) }
                    thread { actor(FindingSinkUnicastSubscribeNpeTest::subscribe) }
                }
                post { actor(FindingSinkUnicastSubscribeNpeTest::received) }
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

// reactor-core 3.8.8 — Sinks.many().multicast().directBestEffort(): a subscriber that arrives while the sink
// is being failed with tryEmitError receives onComplete instead of onError.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks

class FindingSinkBestEffortErrorReplayTest {
    private val sink = Sinks.many().multicast().directBestEffort<Int>()

    @Operation(nonParallelGroup = "emitter") fun tryEmitError(): String = sink.tryEmitError(BOOM).name

    /** Subscribes a new subscriber and returns the terminal signal it has received when `subscribe` returns. */
    @Operation fun subscribe(): String {
        val subscriber = Recorder()
        sink.asFlux().subscribe(subscriber)
        return subscriber.terminal()
    }

    // One thread fails the sink, another one subscribes. The sink is never completed,
    // so the subscriber may see `active` (it will get the error) or `error`, never `complete`.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSinkBestEffortErrorReplayTest::tryEmitError) }
                    thread { actor(FindingSinkBestEffortErrorReplayTest::subscribe) }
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

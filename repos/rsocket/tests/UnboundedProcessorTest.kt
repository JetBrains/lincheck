// rsocket-core 1.1.5 — io.rsocket.internal.UnboundedProcessor ("A Processor implementation that takes a custom queue
// and allows only a single subscriber. The implementation keeps the order of signals.", UnboundedProcessor.java:40-44).
//
// cancel() racing with an emission: every frame must be released exactly as in a sequential order
// (cancel discards the buffered frames, a later emission is rejected and released), none delivered.
// One producer thread, one subscriber thread (Reactive Streams: cancel comes from the subscriber).
// The scenarios that race the drain loop with a terminal signal are FindingUnboundedProcessorLostFrameTest and
// UnboundedProcessorFinalFrameTest.
import io.rsocket.internal.UnboundedProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class UnboundedProcessorTest {
    companion object { init { RSocketWarmUp.touch() } }

    private val recorder = FrameRecorder()
    private val processor = UnboundedProcessor().also { it.subscribe(recorder) }
    private val frames = ArrayList<Frame>()

    private fun frame(id: Int): Frame = Frame(id).also { synchronized(frames) { frames += it } }

    @Operation fun emit(id: Int): Boolean = processor.tryEmitNormal(frame(id))
    @Operation fun cancel() = processor.cancel()
    @Operation fun received(): String = recorder.log()

    /** Ids of the frames that were released (discarded), in emission order. */
    @Operation fun released(): String =
        synchronized(frames) { frames.filter { it.released }.joinToString(",") { it.id.toString() } }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // A. cancel() racing with an emission: both frames must be released, none delivered.
            addCustomScenario {
                initial { actor(UnboundedProcessorTest::emit, 1) }
                parallel {
                    thread { actor(UnboundedProcessorTest::cancel) }
                    thread { actor(UnboundedProcessorTest::emit, 2) }
                }
                post {
                    actor(UnboundedProcessorTest::received)
                    actor(UnboundedProcessorTest::released)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

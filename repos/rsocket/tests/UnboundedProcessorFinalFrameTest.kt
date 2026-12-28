// rsocket-core 1.1.5 — io.rsocket.internal.UnboundedProcessor: the F1 race (FindingUnboundedProcessorLostFrameTest)
// through the non-deprecated terminal API and the unbounded-demand branch of the drain loop
// (UnboundedProcessor.java:344-372 instead of 374-384).
//
// One producer thread (tryEmitNormal, then tryEmitFinal: the shape of ResumableDuplexConnection.sendErrorAndClose,
// which emits the ERROR frame with tryEmitFinal after the frames sent with sendFrame) and the subscriber thread
// (request) run at the same time; the subscriber thread drains the queue.
import io.rsocket.internal.UnboundedProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class UnboundedProcessorFinalFrameTest {
    companion object { init { RSocketWarmUp.touch() } }

    private val recorder = FrameRecorder()
    private val processor = UnboundedProcessor().also { it.subscribe(recorder) }

    @Operation fun emit(id: Int): Boolean = processor.tryEmitNormal(Frame(id))
    @Operation fun emitFinal(id: Int): Boolean = processor.tryEmitFinal(Frame(id))
    @Operation fun requestAll() = processor.request(Long.MAX_VALUE)
    @Operation fun received(): String = recorder.log()

    // Frame 1 is buffered before the subscriber requests; the producer then emits frame 2 and the final frame 3.
    // Every sequential order delivers "1,2,3,complete".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(UnboundedProcessorFinalFrameTest::emit, 1) }
                parallel {
                    thread { actor(UnboundedProcessorFinalFrameTest::requestAll) }
                    thread {
                        actor(UnboundedProcessorFinalFrameTest::emit, 2)
                        actor(UnboundedProcessorFinalFrameTest::emitFinal, 3)
                    }
                }
                post { actor(UnboundedProcessorFinalFrameTest::received) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

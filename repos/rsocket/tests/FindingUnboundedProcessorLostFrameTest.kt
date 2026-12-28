// rsocket-core 1.1.5 — io.rsocket.internal.UnboundedProcessor: the subscriber receives onComplete() although a
// frame emitted before the completion was never delivered; the frame is released (discarded).
//
// One producer thread signals onNext(2) and onComplete() — exactly what an upstream publisher does when the
// processor is subscribed to it (UnboundedProcessor is a CoreSubscriber); tryEmitNormal is the same code as onNext.
// The subscriber thread requests one frame and thereby drains the queue.
// Every signal of the producer comes from one thread and every request from the other, as the Reactive Streams
// rules ask.
import io.rsocket.internal.UnboundedProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingUnboundedProcessorLostFrameTest {
    companion object { init { RSocketWarmUp.touch() } }

    private val recorder = FrameRecorder()
    private val processor = UnboundedProcessor().also { it.subscribe(recorder) }

    @Operation fun emit(id: Int): Boolean = processor.tryEmitNormal(Frame(id))
    @Suppress("DEPRECATION")
    @Operation fun complete() = processor.onComplete()
    @Operation fun requestOne() = processor.request(1)
    @Operation fun received(): String = recorder.log()

    // Frame 1 is buffered before the subscriber requests one frame; the producer then emits frame 2 and completes.
    // Every sequential order delivers "1," and keeps frame 2 buffered for a later request: no completion yet.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingUnboundedProcessorLostFrameTest::emit, 1) }
                parallel {
                    thread { actor(FindingUnboundedProcessorLostFrameTest::requestOne) }
                    thread {
                        actor(FindingUnboundedProcessorLostFrameTest::emit, 2)
                        actor(FindingUnboundedProcessorLostFrameTest::complete)
                    }
                }
                post { actor(FindingUnboundedProcessorLostFrameTest::received) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// rsocket-core 1.1.5 — io.rsocket.internal.UnboundedProcessor: a normal frame overtakes a prioritized frame that the
// same producer thread emitted before it ("1,3,2").
// The drain loop polls the priority queue and then the normal queue (UnboundedProcessor.java:350-356); both
// emissions can land between the two polls.
// Sequentially, a prioritized frame is never delivered after a normal frame emitted later by the same thread:
// the orders give "1,2,3," or "2,1,3,".
import io.rsocket.internal.UnboundedProcessor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingUnboundedProcessorPriorityOrderTest {
    companion object { init { RSocketWarmUp.touch() } }

    private val recorder = FrameRecorder()
    private val processor = UnboundedProcessor().also { it.subscribe(recorder) }

    @Operation fun emit(id: Int): Boolean = processor.tryEmitNormal(Frame(id))
    @Operation fun emitPrioritized(id: Int): Boolean = processor.tryEmitPrioritized(Frame(id))
    @Operation fun requestAll() = processor.request(Long.MAX_VALUE)
    @Operation fun received(): String = recorder.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingUnboundedProcessorPriorityOrderTest::emit, 1) }
                parallel {
                    thread { actor(FindingUnboundedProcessorPriorityOrderTest::requestAll) }
                    thread {
                        actor(FindingUnboundedProcessorPriorityOrderTest::emitPrioritized, 2)
                        actor(FindingUnboundedProcessorPriorityOrderTest::emit, 3)
                    }
                }
                post { actor(FindingUnboundedProcessorPriorityOrderTest::received) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

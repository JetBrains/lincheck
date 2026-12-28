// Diagnostic for the TIMEOUT of IterablePublisherTest and IterablePublisherSmallTest under sc and jmm (classic passes
// in 25-30 s): the same custom scenario with only 20 executions and an executor written as a plain class (no
// invokedynamic lambda in the test). If this still times out, the experimental checker does not finish even one
// small scenario of IterablePublisher.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.jkiss.dbeaver.model.ai.utils.IterablePublisher
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

class ToolGapPublisherTimeoutTest {
    private val recorder = IntRecorder()
    private val requested = AtomicLong()

    init {
        val source = ArrayList<Int>()
        source.add(1); source.add(2); source.add(3)
        IterablePublisher<Int>(source, DirectExecutor()).subscribe(recorder)
    }

    @Operation fun request1() {
        requested.addAndGet(1); recorder.subscription.request(1)
    }

    @Operation fun request2() {
        requested.addAndGet(2); recorder.subscription.request(2)
    }

    @Validate fun signals() = recorder.verify(requested.get())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapPublisherTimeoutTest::request1) }
                    thread { actor(ToolGapPublisherTimeoutTest::request2) }
                }
                post { actor(ToolGapPublisherTimeoutTest::request1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

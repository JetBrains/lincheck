// Tool gap reproducer: a lambda that captures the test instance and reads one of its fields.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

class ToolGapLambdaCaptureTest {
    private val calls = AtomicInteger()
    private val task = Supplier { calls.incrementAndGet() }   // captures `this`, reads `this.calls` when called

    @Operation fun call(): Int = task.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            addCustomScenario {
                parallel { thread { actor(ToolGapLambdaCaptureTest::call) }; thread { actor(ToolGapLambdaCaptureTest::call) } }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

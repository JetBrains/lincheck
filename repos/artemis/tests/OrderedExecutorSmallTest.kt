// Apache Artemis 2.57.0 — OrderedExecutor over a direct executor, one task per submitter.
// OrderedExecutorTest (two tasks per submitter) timed out under `sc` and `jmm`; this is the smallest hand-off:
// whoever finds the executor idle drains the queue, the other submitter must have its task run by it.
// Uses DirectExecutor, Append and AppendAndYield from OrderedExecutorTest.kt.
import org.apache.activemq.artemis.utils.actors.OrderedExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class OrderedExecutorSmallTest {
    private val log = ArrayList<Int>()
    private val exec = OrderedExecutor(DirectExecutor())

    @Operation fun execute(id: Int) = exec.execute(Append(log, id))
    @Operation fun executeYielding(id: Int) = exec.execute(AppendAndYield(log, id, exec))
    // Only called after the parallel part: the log is a plain list written by the tasks.
    @Operation fun log(): List<Int> = ArrayList(log)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            addCustomScenario {
                parallel {
                    thread { actor(OrderedExecutorSmallTest::execute, 1) }
                    thread { actor(OrderedExecutorSmallTest::execute, 2) }
                }
                post { actor(OrderedExecutorSmallTest::log) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(OrderedExecutorSmallTest::executeYielding, 1) }
                    thread { actor(OrderedExecutorSmallTest::execute, 2) }
                }
                post { actor(OrderedExecutorSmallTest::log) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises ProcessorBase (SLF4J logger, ThreadLocal) once, outside the model checker.
        init {
            val warmLog = ArrayList<Int>()
            val warm = OrderedExecutor(DirectExecutor())
            warm.execute(Append(warmLog, 1))
            check(warmLog == listOf(1))
        }
    }
}

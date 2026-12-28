// Apache Artemis 2.57.0 — OrderedExecutor (ProcessorBase) over a direct executor: execute() adds the task to a
// ConcurrentLinkedQueue and, when the volatile `state` is NOT_RUNNING, drains the queue itself after a CAS to
// RUNNING; the drainer re-checks the queue after its CAS back to NOT_RUNNING, and a task that calls yield()
// makes the drainer stop and resubmit itself.
// Contract (class Javadoc): tasks run in order; every submitted task must run. The executed tasks append their
// ids to a log that is read after the parallel part.
import org.apache.activemq.artemis.utils.actors.OrderedExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor

internal class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

internal class Append(private val log: MutableList<Int>, private val id: Int) : Runnable {
    override fun run() { log.add(id) }
}

internal class AppendAndYield(
    private val log: MutableList<Int>, private val id: Int, private val exec: OrderedExecutor,
) : Runnable {
    override fun run() { log.add(id); exec.`yield`() }
}

class OrderedExecutorTest {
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
            invocationsPerScenario = 2000
            // 1. Two submitters, two tasks each: whoever finds the executor idle drains the queue.
            addCustomScenario {
                parallel {
                    thread { actor(OrderedExecutorTest::execute, 1); actor(OrderedExecutorTest::execute, 2) }
                    thread { actor(OrderedExecutorTest::execute, 3); actor(OrderedExecutorTest::execute, 4) }
                }
                post { actor(OrderedExecutorTest::log) }
            }
            // 2. The same with yielding tasks: the drainer stops after the task and resubmits itself.
            addCustomScenario {
                parallel {
                    thread { actor(OrderedExecutorTest::executeYielding, 1); actor(OrderedExecutorTest::execute, 2) }
                    thread { actor(OrderedExecutorTest::execute, 3); actor(OrderedExecutorTest::executeYielding, 4) }
                }
                post { actor(OrderedExecutorTest::log) }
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
            warm.execute(AppendAndYield(warmLog, 2, warm))
            check(warmLog == listOf(1, 2))
        }
    }
}

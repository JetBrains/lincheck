// Jetty 12.1.16 — SerializedInvoker: tasks offered by several threads run one at a time, in offer order.
// The invoker links tasks with getAndSet on the tail and a lazySet (release) of the predecessor's `_next`;
// the thread that finds the invoker idle runs its own task and then every task linked behind it.
// The tasks below write plain fields: they only stay consistent if the invoker orders every task after the
// previous one (happens-before), as a lock would.
import org.eclipse.jetty.util.thread.SerializedInvoker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SerializedInvokerTest {
    private val invoker = SerializedInvoker()
    private val log = IntArray(4)
    private var size = 0
    private var running = false
    private var overlaps = 0

    private fun record(id: Int) {
        if (running) overlaps++
        running = true
        log[size] = id
        size++
        running = false
    }

    @Operation fun run(id: Int) = invoker.run(object : Runnable { override fun run() = record(id) })

    // Only called after the parallel part: when every thread has returned, every task has run.
    // The task ids in execution order, then minus the number of tasks that started while another one was running.
    @Operation fun result(): List<Int> = log.take(size) + listOf(-overlaps)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(SerializedInvokerTest::run, 1) }
                    thread { actor(SerializedInvokerTest::run, 2) }
                }
                post { actor(SerializedInvokerTest::result) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(SerializedInvokerTest::run, 1); actor(SerializedInvokerTest::run, 2) }
                    thread { actor(SerializedInvokerTest::run, 3) }
                }
                post { actor(SerializedInvokerTest::result) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(SerializedInvokerTest::run, 1) }
                    thread { actor(SerializedInvokerTest::run, 2) }
                    thread { actor(SerializedInvokerTest::run, 3) }
                }
                post { actor(SerializedInvokerTest::result) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises SerializedInvoker, its Link class and their SLF4J loggers once, outside the checker.
        init {
            var ran = 0
            SerializedInvoker().run(Runnable { ran++ })
            check(ran == 1)
        }
    }
}

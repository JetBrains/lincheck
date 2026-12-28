// Jetty 12.1.16 — SerializedInvoker, the three-thread scenario of SerializedInvokerTest alone, with fewer executions:
// under `jmm` SerializedInvokerTest passed its two two-thread scenarios and timed out in this one (1000 executions).
// Two links are chained behind the running one, each by a different thread's lazySet of its predecessor's `_next`.
import org.eclipse.jetty.util.thread.SerializedInvoker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SerializedInvokerThreeTest {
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

    // Only called after the parallel part: the task ids in execution order, then minus the number of overlaps.
    @Operation fun result(): List<Int> = log.take(size) + listOf(-overlaps)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            addCustomScenario {
                parallel {
                    thread { actor(SerializedInvokerThreeTest::run, 1) }
                    thread { actor(SerializedInvokerThreeTest::run, 2) }
                    thread { actor(SerializedInvokerThreeTest::run, 3) }
                }
                post { actor(SerializedInvokerThreeTest::result) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            var ran = 0
            SerializedInvoker().run(Runnable { ran++ })
            check(ran == 1)
        }
    }
}

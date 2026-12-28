// airlift concurrent 305 — BoundedExecutor (@ThreadSafe): "Guarantees that no more than maxThreads will be used to
// execute tasks", and "Tasks submitted to a BoundedExecutor is guaranteed to have those tasks handed to threads in
// that order" (BoundedExecutor.java:16-29). One thread, a direct core executor: whoever raises queueSize from 0
// drains the ConcurrentLinkedQueue; the other submitter's task must be run by the drainer.
import io.airlift.concurrent.BoundedExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A task that records its id in the test's log. */
class RecordTask(private val test: BoundedExecutorTest, private val id: Int) : Runnable {
    override fun run() = test.record(id)
}

class BoundedExecutorTest {
    // A plain list: with maxThreads = 1 the executor itself must order the tasks that write it.
    private val log = ArrayList<Int>(8)
    private val running = AtomicInteger()
    private val overlap = AtomicBoolean()
    private val executor = BoundedExecutor(DirectExecutor(), 1)

    fun record(id: Int) {
        if (running.incrementAndGet() > 1) overlap.set(true)
        log.add(id)
        running.decrementAndGet()
    }

    @Operation fun execute(id: Int) = executor.execute(RecordTask(this, id))

    // Only called after the parallel part.
    @Operation fun log(): String {
        val sb = StringBuilder()
        for (i in 0 until log.size) sb.append(log[i]).append(' ')
        return sb.append("overlap=").append(overlap.get()).toString()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                parallel {
                    thread { actor(BoundedExecutorTest::execute, 1) }
                    thread { actor(BoundedExecutorTest::execute, 2) }
                }
                post { actor(BoundedExecutorTest::log) }
            }
            // Thread 1's tasks must run in submission order (1 before 3).
            addCustomScenario {
                parallel {
                    thread {
                        actor(BoundedExecutorTest::execute, 1)
                        actor(BoundedExecutorTest::execute, 3)
                    }
                    thread { actor(BoundedExecutorTest::execute, 2) }
                }
                post { actor(BoundedExecutorTest::log) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises BoundedExecutor (static airlift Logger) once, outside the model checker.
        init {
            val t = BoundedExecutorTest()
            t.execute(1); t.execute(2)
            check(t.log() == "1 2 overlap=false")
        }
    }
}

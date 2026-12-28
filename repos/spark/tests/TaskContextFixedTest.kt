// Apache Spark master 8aa711ca — org.apache.spark.TaskContextImpl after SPARK-60222 (apache/spark#59663, commit
// ff82f3a67e), the fix of the two 4.3.0 races of FindingTaskContextCompletionSkippedTest and
// FindingTaskContextFailureListenerLostTest. The master file is compiled from scala-src/ as TaskContextImplFixed:
// the only change is the name of the class and of its companion object (lines 50, 67, 844), so that it can sit on
// the classpath next to the 4.3.0 class. Same two scenarios, one per context:
//   1. markTaskCompleted() || markInterrupted() with a failing interrupt listener (the kill thread runs the failure
//      listeners): the completing thread now waits for a handover and runs the completion listeners itself;
//   2. markTaskCompleted() with a failing completion listener || addTaskCompletionListener(): the failure listeners
//      now run nested in the completing thread's invocation, and the claim is made together with `completed = true`.
// The handover wait logs a warning every listenerHandoverWarnIntervalMs (default 10 s) with the holder's stack
// trace; the test sets it to one day so that the wait is a plain wait()/notifyAll() handshake.
import org.apache.spark.TaskContextImplFixed
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Properties

class TaskContextFixedTest {
    private val ctxA = fixedContext()
    private val ctxB = fixedContext()
    private val recorderA = Recorder(1)
    private val recorderB = Recorder(3)

    init {
        ctxA.addTaskCompletionListener(recorderA.completion(0))
        ctxA.addTaskFailureListener(recorderA.failure(0))
        ctxA.addTaskInterruptListener(recorderA.failingInterrupt(0))
        ctxB.addTaskCompletionListener(recorderB.completion(0))
        ctxB.addTaskCompletionListener(recorderB.failingCompletion(1))
        ctxB.addTaskFailureListener(recorderB.failure(0))
    }

    @Operation fun markTaskCompletedA() = ctxA.markTaskCompleted(Spark.none())
    @Operation fun markInterruptedA() = ctxA.markInterrupted("killed")
    @Operation fun listenersRunA(): String = recorderA.summary(listOf("C"), listOf("F"), listOf("I"))

    @Operation fun markTaskCompletedB() = ctxB.markTaskCompleted(Spark.none())
    @Operation fun addTaskCompletionListenerB() { ctxB.addTaskCompletionListener(recorderB.completion(2)) }
    @Operation fun listenersRunB(): String = recorderB.summary(listOf("C0", "C1", "C2"), listOf("F"))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(TaskContextFixedTest::markTaskCompletedA) }
                    thread { actor(TaskContextFixedTest::markInterruptedA) }
                }
                post { actor(TaskContextFixedTest::listenersRunA) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(TaskContextFixedTest::markTaskCompletedB) }
                    thread { actor(TaskContextFixedTest::addTaskCompletionListenerB) }
                }
                post { actor(TaskContextFixedTest::listenersRunB) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        fun fixedContext(): TaskContextImplFixed {
            val ctx = TaskContextImplFixed(0, 0, 0, 0L, 0, 1, null, Properties(), null, null, Spark.cpus(), Spark.noResources())
            ctx.`listenerHandoverWarnIntervalMs_$eq`(86_400_000L)
            return ctx
        }

        // Also loads org.apache.spark.util.Utils (Utils.isFatalError guards the catch clauses of the master code).
        init { Spark.warmUpTaskContext(fixedContext()) }
    }
}

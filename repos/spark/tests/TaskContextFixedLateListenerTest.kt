// Apache Spark master 8aa711ca — TaskContextImpl after SPARK-60222 (compiled from scala-src/ as TaskContextImplFixed,
// see TaskContextFixedTest), scenario 2 of TaskContextFixedTest alone: markTaskCompleted() with a failing completion
// listener || addTaskCompletionListener(). This is FindingTaskContextFailureListenerLostTest on the master code.
// Scenario 1 (completion while a kill thread runs the failure listeners) goes through the handover wait, a timed
// Object.wait in a loop with a System.nanoTime() deadline, which the checkers cannot run (ToolGapTimedWaitDeadlineTest);
// this scenario never waits for a handover: the completing thread claims the invocation in the same synchronized
// block that sets `completed`, so the other thread can only leave its listener to it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class TaskContextFixedLateListenerTest : FailingCompletionVsLateListenerScenario(TaskContextFixedTest.fixedContext()) {
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { Spark.warmUpTaskContext(TaskContextFixedTest.fixedContext()) }
    }
}

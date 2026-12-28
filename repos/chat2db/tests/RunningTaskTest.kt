// Chat2DB @96428d5a — RunningTask: registration and cancellation of a task's cancelable resources
// (one monitor, cancellation run outside it through an executor), custom scenarios under the three checkers.
package ai.chat2db.community.domain.core.impl.task

import ai.chat2db.community.domain.api.service.task.TaskCancelable
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicIntegerArray

/** Runs the cancellation on the calling thread, so it is part of the operation that triggers it. */
class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/** A resource (a running JDBC statement in the product) that counts how often it was cancelled. */
class CountingResource(private val counts: AtomicIntegerArray, private val index: Int) : TaskCancelable {
    override fun cancel() { counts.incrementAndGet(index) }
}

/**
 * The cancellation runs outside the lock (RunningTask.java:75-93), so the counts are read only in the post part.
 * The contract is in `LocalTaskManager.cancelTask`: "the task's future is cancelled and every registered resource
 * (running JDBC statements) is cancelled" (LocalTaskManager.java:137-141); a resource registered after the
 * cancellation is cancelled at once (RunningTask.java:111-122).
 */
class RunningTaskTest {
    private val counts = AtomicIntegerArray(2)
    private val resources = arrayOf(CountingResource(counts, 0), CountingResource(counts, 1))
    private val task = RunningTask(2L, DirectExecutor())

    @Operation fun register(r: Int) = task.registerCancelable(resources[r])
    @Operation fun clear(r: Int) = task.clearCancelable(resources[r])
    @Operation fun requestCancellation(): Boolean = task.requestCancellation(false)
    @Operation fun cancelResources() = task.cancelResources()
    @Operation fun close() = task.close()
    @Operation fun cancelled(r: Int): Int = counts.get(r)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // A resource registered while the cancellation runs is cancelled exactly once.
            addCustomScenario {
                initial { actor(RunningTaskTest::register, 0) }
                parallel {
                    thread { actor(RunningTaskTest::register, 1) }
                    thread { actor(RunningTaskTest::requestCancellation) }
                }
                post { actor(RunningTaskTest::cancelled, 0); actor(RunningTaskTest::cancelled, 1) }
            }
            // An import failure (cancelResources) racing a user's cancel request and a new statement.
            addCustomScenario {
                initial { actor(RunningTaskTest::register, 0) }
                parallel {
                    thread { actor(RunningTaskTest::requestCancellation) }
                    thread { actor(RunningTaskTest::cancelResources); actor(RunningTaskTest::register, 1) }
                }
                post { actor(RunningTaskTest::cancelled, 0); actor(RunningTaskTest::cancelled, 1) }
            }
            // The runner closes the task while it is cancelled; a closed task refuses a second request.
            addCustomScenario {
                initial { actor(RunningTaskTest::register, 0) }
                parallel {
                    thread { actor(RunningTaskTest::close) }
                    thread { actor(RunningTaskTest::requestCancellation) }
                }
                post { actor(RunningTaskTest::cancelled, 0); actor(RunningTaskTest::requestCancellation) }
            }
            // A statement that is closed (clear) while the cancellation runs.
            addCustomScenario {
                parallel {
                    thread { actor(RunningTaskTest::register, 0); actor(RunningTaskTest::clear, 0) }
                    thread { actor(RunningTaskTest::requestCancellation); actor(RunningTaskTest::register, 1) }
                }
                post { actor(RunningTaskTest::cancelled, 0); actor(RunningTaskTest::cancelled, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

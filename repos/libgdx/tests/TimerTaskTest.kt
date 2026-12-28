// libGDX 1.14.2 — Timer / Timer.Task / Timer.TimerThread: tasks are scheduled from any thread, made due by the
// timer thread (TimerThread.run -> Timer.update -> TimerThread.addPostedTask, which posts one `runPostedTasks`
// runnable to the application, Timer.java:144-166, 287-331), and run on the application's main loop thread
// (TimerThread.runPostedTasks, lines 315-324). Task.cancel "can be called at any time" and promises "It will not be
// executed until it is scheduled again" (lines 219-220); the class comment names the locks that make the class safe
// for several threads (lines 27-30).
// Roles: `tick` is the timer thread (non-parallel group "timer"), `frame` the main loop thread (group "app");
// scheduling, cancelling and the queries may run on any thread. Random scenarios, plus one custom scenario where the
// timer thread makes a task due while another thread cancels it (the cancel-during-frame race has its own test,
// FindingTimerCancelDuringFrameTest).
package com.badlogic.gdx.utils

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class TimerTaskTest {
    private val app = FrameApp()
    init {
        TimerFixture.reset(app)
    }
    private val timer = Timer()
    private val task = CountingTask()

    /** `scheduleTask(task, 0)`; false when the task is already scheduled ("may not be scheduled twice"). */
    @Operation
    fun schedule(): Boolean = try {
        timer.scheduleTask(task, 0f)
        true
    } catch (e: IllegalArgumentException) {
        false
    }

    @Operation
    fun cancel() = task.cancel()

    @Operation
    fun isScheduled(): Boolean = task.isScheduled

    /** How often the task has run so far. */
    @Operation
    fun runs(): Int = task.runs

    /** The timer thread: one pass of TimerThread.run. */
    @Operation(nonParallelGroup = "timer")
    fun tick() = TimerFixture.tick()

    /** The main loop thread: one frame; returns how often the task ran in it. */
    @Operation(nonParallelGroup = "app")
    fun frame(): Int {
        val before = task.runs
        app.frame()
        return task.runs - before
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
            addCustomScenario {
                initial { actor(TimerTaskTest::schedule) }
                parallel {
                    thread { actor(TimerTaskTest::tick); actor(TimerTaskTest::frame) }
                    thread { actor(TimerTaskTest::cancel); actor(TimerTaskTest::schedule) }
                }
                post { actor(TimerTaskTest::tick); actor(TimerTaskTest::frame) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

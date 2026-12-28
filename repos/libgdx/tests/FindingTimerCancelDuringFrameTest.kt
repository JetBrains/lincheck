// libGDX 1.14.2 — Timer.Task.cancel() returns, and the task runs afterwards.
// The timer thread has made a one-shot task due: it is in TimerThread.postedTasks and `runPostedTasks` is posted to
// the application (Timer.java:152-162, 326-331). The main loop thread runs `runPostedTasks`, which moves the posted
// tasks into `runTasks` under the `postedTasks` lock and then runs them outside the lock (lines 315-324). Another
// thread cancels the task: `cancel` removes it from `postedTasks` (line 222), where it is no longer, and returns.
// Then the main loop thread runs it. Task.cancel: "It will not be executed until it is scheduled again. This method
// can be called at any time." (lines 219-220).
// `runs()` right after `cancel()` reads 0 — the task had not run when `cancel` returned — and the frame still runs
// it: no sequential order of frame(), cancel() and runs() gives frame() = 1 and runs() = 0.
package com.badlogic.gdx.utils

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTimerCancelDuringFrameTest {
    private val app = FrameApp()
    init {
        TimerFixture.reset(app)
    }
    private val timer = Timer()
    private val task = CountingTask()

    @Operation
    fun schedule() {
        timer.scheduleTask(task, 0f)
    }

    @Operation
    fun cancel() = task.cancel()

    @Operation
    fun runs(): Int = task.runs

    @Operation(nonParallelGroup = "timer")
    fun tick() = TimerFixture.tick()

    @Operation(nonParallelGroup = "app")
    fun frame(): Int {
        val before = task.runs
        app.frame()
        return task.runs - before
    }

    // The task is due and posted; the main loop runs a frame while another thread cancels the task.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingTimerCancelDuringFrameTest::schedule); actor(FindingTimerCancelDuringFrameTest::tick) }
                parallel {
                    thread { actor(FindingTimerCancelDuringFrameTest::frame) }
                    thread { actor(FindingTimerCancelDuringFrameTest::cancel); actor(FindingTimerCancelDuringFrameTest::runs) }
                }
                post { actor(FindingTimerCancelDuringFrameTest::runs) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * The same gap without a second thread: task A runs first in a frame and cancels task B, which was posted in the
     * same frame; B runs anyway. Plain single-threaded check (not a Lincheck test); fails when B runs.
     */
    @Test
    fun cancelLaterTaskOfSameFrame() {
        val app = FrameApp()
        TimerFixture.reset(app)
        val timer = Timer()
        val b = CountingTask()
        val a = object : Timer.Task() {
            override fun run() {
                b.cancel()
            }
        }
        timer.scheduleTask(a, 0f)
        timer.scheduleTask(b, 0f)
        TimerFixture.tick()
        val posted = TimerFixture.postedTasks()
        check(posted.size == 2 && posted[0] === a) { "unexpected posted tasks" }
        app.frame()
        println("cancelLaterTaskOfSameFrame: B ran ${b.runs} time(s) after A cancelled it in the same frame")
        check(b.runs == 0) { "task B ran after it was cancelled (runs=${b.runs})" }
    }
}

// libGDX 1.14.2 — verifier's check of F1 without a second cancelling thread.
// Task A and task B become due in the same Timer.update pass of the timer thread, so both are in postedTasks and one
// runPostedTasks runnable is posted (Timer.java:152-162, 326-331). The game thread runs that runnable: it copies
// [A, B] into runTasks and runs them in order (lines 315-324). A's run() cancels B; cancel() removes B from
// postedTasks, where it no longer is (lines 220-232, 333-339), and B runs anyway. Task.cancel: "It will not be
// executed until it is scheduled again." (line 219).
// `plain` uses the real timer thread and no test fixture; `classic` runs the same steps under Lincheck's classic
// checker, with TimerFixture.tick() as the timer thread's pass (TimerSupport.kt).
package com.badlogic.gdx.utils

import com.badlogic.gdx.Gdx
import org.jetbrains.lincheck.Lincheck
import org.junit.Test

class VerifyTimerSameFrameCancelTest {

    @Test
    fun plain() {
        Gdx.files = null
        val app = FrameApp()
        Gdx.app = app
        val timer = Timer() // creates Timer.thread and starts the real "Timer" thread (Timer.java:276-285)
        val timerThread = Timer.thread

        fun postedTasks(): List<Timer.Task> =
            synchronized(timerThread.postedTasks) { (0 until timerThread.postedTasks.size).map { timerThread.postedTasks.get(it) } }

        fun awaitPosted(count: Int): List<Timer.Task> {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (true) {
                val posted = postedTasks()
                if (posted.size == count) return posted
                check(System.nanoTime() < deadline) { "the timer thread did not post $count tasks: $posted" }
                Thread.sleep(1)
            }
        }

        // mode: "control" (the game thread cancels B before the frame), "cancel" (A cancels B),
        // "reschedule" (A cancels B and schedules it again in 60 s).
        fun scenario(mode: String): Pair<Int, String> {
            val b = CountingTask()
            var runsWhenCancelled = -1
            val a = object : Timer.Task() {
                override fun run() {
                    if (mode == "control") return
                    b.cancel()
                    runsWhenCancelled = b.runs
                    if (mode == "reschedule") timer.scheduleTask(b, 60f)
                }
            }
            // Holding threadLock, the timer thread cannot run Timer.update between the two calls: both tasks become
            // due in one pass and are posted together, A first.
            synchronized(Timer.threadLock) {
                timer.scheduleTask(a, 0f)
                timer.scheduleTask(b, 0f)
            }
            val posted = awaitPosted(2)
            check(posted[0] === a && posted[1] === b) { "unexpected posted tasks" }
            if (mode == "control") b.cancel()
            app.frame() // the game thread: runs the posted runPostedTasks
            val line = "$mode: B.runs=${b.runs} (B.runs when A cancelled it: $runsWhenCancelled), " +
                "B.isScheduled()=${b.isScheduled}, postedTasks after the frame=${postedTasks().size}"
            b.cancel()
            return b.runs to line
        }

        val control = scenario("control")
        val cancel = scenario("cancel")
        val reschedule = scenario("reschedule")
        println("VerifyTimerSameFrameCancelTest.plain")
        println("  " + control.second)
        println("  " + cancel.second)
        println("  " + reschedule.second)
        check(control.first == 0) { "set-up: B ran although it was cancelled before the frame" }
        check(cancel.first == 0 && reschedule.first == 0) {
            "task B ran in the frame after task A had cancelled it (cancel: ${cancel.first}, reschedule: ${reschedule.first})"
        }
    }

    @Test
    fun classic() {
        TimerFixture.reset(FrameApp()) // ends the real timer thread before the run (TimerSupport.kt)
        Lincheck.runConcurrentTest(100) {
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
            app.frame()
            check(b.runs == 0) { "task B ran in the frame after task A had cancelled it (runs=${b.runs})" }
        }
    }
}

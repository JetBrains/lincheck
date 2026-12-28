// libGDX 1.14.2 — shared fixture of the Timer tests.
// The tests live in package com.badlogic.gdx.utils to reach the package-private pieces of Timer that its timer thread
// uses: Timer.threadLock, Timer.thread (the TimerThread), TimerThread.instances / postedTasks / runTasks /
// pauseTimeMillis, and Timer.update (Timer.java:32-33, 144, 264-269).
package com.badlogic.gdx.utils

import com.badlogic.gdx.Application
import com.badlogic.gdx.ApplicationListener
import com.badlogic.gdx.ApplicationLogger
import com.badlogic.gdx.Audio
import com.badlogic.gdx.Files
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Graphics
import com.badlogic.gdx.Input
import com.badlogic.gdx.LifecycleListener
import com.badlogic.gdx.Net
import com.badlogic.gdx.Preferences
import com.badlogic.gdx.utils.Array as GdxArray

/**
 * Stand-in for `Gdx.app`. `postRunnable` queues the runnable under a lock and [frame] runs the queued runnables
 * outside the lock, like one pass of the backends' main loop (`Lwjgl3Application.loop`, `HeadlessApplication
 * .executeRunnables`). With [refusePosts] it throws from `postRunnable` instead (used once, to end the real timer
 * thread, see [TimerFixture]).
 */
class FrameApp(private val refusePosts: Boolean = false) : Application {
    private val runnables = GdxArray<Runnable>()
    private val executed = GdxArray<Runnable>()

    override fun postRunnable(runnable: Runnable) {
        if (refusePosts) throw IllegalStateException("FrameApp: posts refused (ends the real timer thread)")
        synchronized(runnables) { runnables.add(runnable) }
    }

    /** One frame of the main loop: takes the posted runnables and runs them. */
    fun frame() {
        synchronized(runnables) {
            executed.clear()
            executed.addAll(runnables)
            runnables.clear()
        }
        for (i in 0 until executed.size) executed.get(i).run()
    }

    override fun getApplicationListener(): ApplicationListener? = null
    override fun getGraphics(): Graphics? = null
    override fun getAudio(): Audio? = null
    override fun getInput(): Input? = null
    override fun getFiles(): Files? = null
    override fun getNet(): Net? = null
    override fun log(tag: String?, message: String?) {}
    override fun log(tag: String?, message: String?, exception: Throwable?) {}
    override fun error(tag: String?, message: String?) {}
    override fun error(tag: String?, message: String?, exception: Throwable?) {}
    override fun debug(tag: String?, message: String?) {}
    override fun debug(tag: String?, message: String?, exception: Throwable?) {}
    override fun setLogLevel(logLevel: Int) {}
    override fun getLogLevel(): Int = Application.LOG_NONE
    override fun setApplicationLogger(applicationLogger: ApplicationLogger?) {}
    override fun getApplicationLogger(): ApplicationLogger? = null
    override fun getType(): Application.ApplicationType = Application.ApplicationType.HeadlessDesktop
    override fun getVersion(): Int = 0
    override fun getJavaHeap(): Long = 0
    override fun getNativeHeap(): Long = 0
    override fun getPreferences(name: String?): Preferences? = null
    override fun getClipboard(): Clipboard? = null
    override fun exit() {}
    override fun addLifecycleListener(listener: LifecycleListener?) {}
    override fun removeLifecycleListener(listener: LifecycleListener?) {}
}

/** A task that counts its runs; it runs on the thread that calls [FrameApp.frame]. */
class CountingTask : Timer.Task() {
    @Volatile @JvmField var runs = 0
    override fun run() {
        runs++
    }
}

/**
 * The timer thread's state without its real thread, set up once per JVM.
 *
 * Every `Timer` registers with the static `Timer.thread`, and the constructor of `TimerThread` starts a real
 * thread (`Timer.java:276-285`) that would run `Timer.update` at wall-clock times. The tests need the same
 * `TimerThread` object without that thread, so that the timer thread's step is an operation of the test ([tick]).
 * The real thread is ended through the public API: a task whose application refuses `postRunnable` is scheduled,
 * the real thread makes it due, `addPostedTask` calls `postRunnable` (line 328), the exception leaves
 * `TimerThread.run` (rethrown at line 299) and the thread ends without `dispose()`, so `Timer.thread` keeps the
 * object. `Gdx.files` stays `null`, so `Timer.thread()` keeps returning it (line 47).
 */
object TimerFixture {
    // Typed as package-private TimerThread, so private: Kotlin does not let a public declaration expose it.
    private val thread: Timer.TimerThread

    init {
        Gdx.files = null
        Gdx.app = FrameApp(refusePosts = true)
        val timer = Timer()
        val t = Timer.thread
        timer.scheduleTask(object : Timer.Task() {
            override fun run() {}
        }, 0f)
        val real = Thread.getAllStackTraces().keys.firstOrNull { it.name == "Timer" }
        real?.join(30_000)
        check(real == null || !real.isAlive) { "the real timer thread did not end" }
        timer.stop()
        check(Timer.thread === t && t.instances.size == 0 && t.postedTasks.size == 0) { "unexpected timer state" }
        thread = t
        warmUp()
    }

    /** Resets the shared timer thread and makes `app` the application of the tasks created next. */
    fun reset(app: FrameApp) {
        val t = thread
        Gdx.app = app
        t.instances.clear()
        t.postedTasks.clear()
        t.runTasks.clear()
    }

    /** The tasks the timer thread has posted and the main loop has not taken yet. */
    fun postedTasks(): List<Timer.Task> = (0 until thread.postedTasks.size).map { thread.postedTasks.get(it) }

    /** One step of the timer thread: the body of `TimerThread.run` (Timer.java:289-302) without the wait. */
    fun tick() {
        val t = thread
        synchronized(Timer.threadLock) {
            if (t.pauseTimeMillis == 0L) {
                // One second after now: every task scheduled with delay 0 is due.
                val timeMillis = System.nanoTime() / 1000000 + 1000
                for (i in 0 until t.instances.size) t.instances.get(i).update(t, timeMillis, 5000)
            }
        }
    }

    /** Runs the operations of the tests once outside the checkers, so that their classes are loaded beforehand. */
    private fun warmUp() {
        val app = FrameApp()
        reset(app)
        val timer = Timer()
        val task = CountingTask()
        timer.scheduleTask(task, 0f)
        task.isScheduled
        tick()
        app.frame()
        task.cancel()
        timer.scheduleTask(task, 0f)
        tick()
        task.cancel()
        app.frame()
        check(task.runs == 1) { "warm-up: ${task.runs} runs" }
        reset(app)
    }
}

// zxingorg 3.5.4 (the zxing.org web application) — fixtures of the DoSTracker tests. DoSTracker is package-private,
// so the tests live in its package com.google.zxing.web.
package com.google.zxing.web

import java.util.Timer
import java.util.TimerTask
import java.util.logging.Level
import java.util.logging.Logger

private val UNSAFE: sun.misc.Unsafe =
    sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }

/**
 * A [Timer] that schedules nothing: DoSTracker's constructor hands it its TrackerTask (DoSTracker.java:57),
 * and the tests run that task themselves, as the single "timer thread" of a Lincheck scenario.
 * Every constructor of [Timer] starts a TimerThread, so instances are made by [newCapturingTimer]
 * with `Unsafe.allocateInstance`, which runs no constructor; nothing of Timer's own state is used.
 */
class CapturingTimer : Timer(true) {
    @JvmField var task: TimerTask? = null

    override fun schedule(task: TimerTask, delay: Long, period: Long) {
        this.task = task
    }
}

fun newCapturingTimer(): CapturingTimer = UNSAFE.allocateInstance(CapturingTimer::class.java) as CapturingTimer

/**
 * Turns off DoSTracker's java.util.logging logger (TrackerTask.run logs at INFO, DoSTracker.java:113).
 * The caller keeps the returned logger in a static field: the LogManager holds loggers weakly.
 */
fun quietDoSTrackerLog(): Logger = Logger.getLogger(DoSTracker::class.java.name).apply { level = Level.OFF }

/** The two client addresses of the scenarios. */
fun host(h: Int): String = if (h == 0) "a" else "b"

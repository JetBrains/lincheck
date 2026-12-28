// libGDX 1.14.2 — a controllable stand-in for the AssetManager's loading thread.
// In package com.badlogic.gdx.utils.async because the constructor of AsyncResult is package-private
// (AsyncResult.java:29).
package com.badlogic.gdx.utils.async

import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import com.badlogic.gdx.utils.Array as GdxArray

/**
 * An [AsyncExecutor] whose tasks run when the test calls [runNext], on the calling thread.
 *
 * `submit` wraps the task in a `FutureTask` as `AsyncExecutor.submit` does through its thread pool
 * (AsyncExecutor.java:57-66) and queues it under a lock (the pool's work queue); [runNext] takes the oldest queued
 * task and runs it, like the pool's single worker thread. The thread pool that the superclass constructor creates is
 * never used (no thread is started).
 */
class ManualAsyncExecutor : AsyncExecutor(1, "ManualAsyncExecutor") {
    private val pending = GdxArray<FutureTask<*>>()

    override fun <T> submit(task: AsyncTask<T>): AsyncResult<T> {
        val future = FutureTask(object : Callable<T> {
            override fun call(): T = task.call()
        })
        synchronized(pending) { pending.add(future) }
        return AsyncResult(future)
    }

    /** Runs the oldest submitted task; false when none is queued. */
    fun runNext(): Boolean {
        val future = synchronized(pending) { if (pending.size == 0) null else pending.removeIndex(0) }
        if (future == null) return false
        future.run()
        return true
    }
}

// Test support (not a test): builds a GlideExecutor over an executor the test controls. GlideExecutor's
// constructor from an ExecutorService is package-private (GlideExecutor.java:233), hence this package.
package com.bumptech.glide.load.engine.executor

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/**
 * A GlideExecutor that runs every task inline on the calling thread ([runTasks] = true),
 * or drops every task ([runTasks] = false): no thread pool inside the checked executions.
 */
fun testGlideExecutor(runTasks: Boolean): GlideExecutor = GlideExecutor(InlineExecutorService(runTasks))

class InlineExecutorService(private val runTasks: Boolean) : AbstractExecutorService() {
    override fun execute(command: Runnable) {
        if (runTasks) command.run()
    }

    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = ArrayList()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
}

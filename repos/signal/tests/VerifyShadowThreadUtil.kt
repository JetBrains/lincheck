// Verifier's test-only shadow of the hunt stub java-src/org/signal/core/util/ThreadUtil.java (out/classes comes
// before lib/local-src.jar on the run classpath). Unless a test installs a fake main looper (mainQueue), it behaves
// like the stub and throws. VerifyEventBusMainStickyTest installs one to model ThreadMode.MAIN: the thread stored in
// mainThread plays Android's main thread, and postToMain() queues the runnable until the test runs the "looper".
package org.signal.core.util

object ThreadUtil {
    const val PRIORITY_BACKGROUND_THREAD = 10

    @JvmField @Volatile var mainThread: Thread? = null
    @JvmField @Volatile var mainQueue: java.util.ArrayList<Runnable>? = null

    @JvmStatic fun isMainThread(): Boolean {
        checkNotNull(mainQueue) { "hunt stub: ThreadUtil.isMainThread is not used by the tests" }
        return Thread.currentThread() === mainThread
    }

    @JvmStatic fun postToMain(runnable: Runnable) {
        val queue = checkNotNull(mainQueue) { "hunt stub: ThreadUtil.postToMain is not used by the tests" }
        queue.add(runnable)
    }
}

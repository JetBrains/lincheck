// Verifier's test-only shadow of the hunt stub java-src/android/os/SystemClock.java, used only by
// VerifyEventBusMainStickyTest: MainThreadPoster.drain() reads the clock to bound one pass (MainThreadPoster.kt:46-48);
// a constant clock lets one pass drain the whole queue.
package android.os

object SystemClock {
    @JvmStatic fun uptimeMillis(): Long = 0L
}

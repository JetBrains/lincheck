package android.os;

/** Hunt stub: only MainThreadPoster's production constructor references it (ThreadMode.MAIN, not tested). */
public final class SystemClock {
  private SystemClock() {}

  public static long uptimeMillis() {
    throw new UnsupportedOperationException("hunt stub: SystemClock is not used by the tests");
  }
}

package org.signal.core.util;

/**
 * Hunt stub of core/util's ThreadUtil (the real one wraps android.os.Looper/Handler/Process).
 * The tests use EventBus only with ThreadMode.POSTING and KeyValueStore only through its
 * @VisibleForTesting constructor, so none of these members takes part in a tested path:
 * the methods throw if they are ever reached.
 */
public final class ThreadUtil {
  /** Upstream: Process.THREAD_PRIORITY_BACKGROUND (10); only used by KeyValueStore's production constructor. */
  public static final int PRIORITY_BACKGROUND_THREAD = 10;

  private ThreadUtil() {}

  public static boolean isMainThread() {
    throw new UnsupportedOperationException("hunt stub: ThreadUtil.isMainThread is not used by the tests");
  }

  public static void postToMain(Runnable runnable) {
    throw new UnsupportedOperationException("hunt stub: ThreadUtil.postToMain is not used by the tests");
  }
}

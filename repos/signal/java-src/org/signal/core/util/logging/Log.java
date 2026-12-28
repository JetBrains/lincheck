package org.signal.core.util.logging;

/**
 * Hunt stub of core-util-jvm's Log object: tag() copies the upstream logic (Log.kt:113-121),
 * w() is a no-op like the default NoopLogger.
 */
public final class Log {
  private Log() {}

  public static String tag(Class<?> clazz) {
    String simpleName = clazz.getSimpleName();
    return simpleName.length() > 23 ? simpleName.substring(0, 23) : simpleName;
  }

  public static void w(String tag, String message) {}
}

package android.util;

/**
 * Test stub: discards log messages (ExoPlayer's util.Log forwards to these methods). Shadows the class of the Android
 * API stub jar, whose methods throw "Stub!".
 */
public final class Log {
    private Log() {}

    public static int d(String tag, String msg) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int e(String tag, String msg) { return 0; }

    public static String getStackTraceString(Throwable tr) {
        return tr == null ? "" : tr.toString();
    }
}

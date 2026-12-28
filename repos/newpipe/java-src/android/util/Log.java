// STUB (not upstream): android.util.Log, the overloads used by SeekbarPreviewThumbnailHolder, as no-ops.
// isLoggable returns false, so the holder never starts a Guava Stopwatch (lines 110 and 206).
package android.util;

public final class Log {
    public static final int DEBUG = 3;

    private Log() {
    }

    public static int d(String tag, String msg) {
        return 0;
    }

    public static int w(String tag, String msg) {
        return 0;
    }

    public static int w(String tag, String msg, Throwable tr) {
        return 0;
    }

    public static int e(String tag, String msg, Throwable tr) {
        return 0;
    }

    public static boolean isLoggable(String tag, int level) {
        return false;
    }
}

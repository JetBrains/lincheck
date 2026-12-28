package android.util;

/** Stub of android.util.Log: drops every message. */
public final class Log {
    private Log() {
    }

    public static int d(String tag, String msg) {
        return 0;
    }

    public static int i(String tag, String msg) {
        return 0;
    }

    public static int w(String tag, String msg) {
        return 0;
    }

    public static int w(String tag, String msg, Throwable tr) {
        return 0;
    }

    public static int e(String tag, String msg) {
        return 0;
    }

    public static int e(String tag, String msg, Throwable tr) {
        return 0;
    }

    public static String getStackTraceString(Throwable tr) {
        return String.valueOf(tr);
    }
}

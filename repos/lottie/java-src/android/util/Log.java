package android.util;

/** Stub of {@code android.util.Log} for Lottie's LogcatLogger: messages go to standard error. */
public final class Log {
    private Log() {
    }

    public static int d(String tag, String msg, Throwable tr) {
        System.err.println("D/" + tag + ": " + msg + (tr == null ? "" : " " + tr));
        return 0;
    }

    public static int w(String tag, String msg, Throwable tr) {
        System.err.println("W/" + tag + ": " + msg + (tr == null ? "" : " " + tr));
        return 0;
    }
}

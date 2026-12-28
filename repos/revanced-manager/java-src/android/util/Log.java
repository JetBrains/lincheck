// Stub of android.util.Log (hunt): the Store only logs through it; the messages do not matter to the tests.
package android.util;

public final class Log {
    private Log() {}

    public static int d(String tag, String msg) { return 0; }

    public static int e(String tag, String msg, Throwable tr) { return 0; }
}

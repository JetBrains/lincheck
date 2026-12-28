package android.os;

/** Stub of android.os.Looper: one main looper; no thread of the tests is a looper thread. */
public final class Looper {
    private static final Looper MAIN = new Looper();

    private Looper() {
    }

    public static Looper getMainLooper() {
        return MAIN;
    }

    public static Looper myLooper() {
        return null;
    }
}

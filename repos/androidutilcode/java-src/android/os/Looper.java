// Stub (hunt), compile-only: ThreadUtils.java refers to Looper in its static initializer and in runOnUiThread,
// neither of which the tests run (they never touch the outer class ThreadUtils). Every member throws, so a test that
// reached Android's main-thread machinery by accident would fail loudly instead of running against a fake.
package android.os;

public final class Looper {
    private Looper() {}
    public static Looper getMainLooper() { throw new UnsupportedOperationException("hunt stub: android.os.Looper is not available"); }
    public static Looper myLooper() { throw new UnsupportedOperationException("hunt stub: android.os.Looper is not available"); }
}

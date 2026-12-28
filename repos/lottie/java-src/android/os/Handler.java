package android.os;

/**
 * Test fake of {@code android.os.Handler}, not Android's implementation: {@link #post(Runnable)} appends the
 * runnable to its looper's message queue (see {@link Looper}), from any thread.
 */
public class Handler {
    private final Looper looper;

    public Handler(Looper looper) {
        if (looper == null) {
            throw new NullPointerException("looper");
        }
        this.looper = looper;
    }

    public final boolean post(Runnable r) {
        looper.enqueue(r);
        return true;
    }

    public final Looper getLooper() {
        return looper;
    }
}

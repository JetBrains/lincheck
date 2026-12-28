package android.os;

/** STUB of android.os.Handler: post() queues the runnable on the fake looper (see Looper). */
public class Handler {
    private final Looper looper;

    public Handler(Looper looper) {
        this.looper = looper;
    }

    public final boolean post(Runnable r) {
        looper.enqueue(r);
        return true;
    }
}

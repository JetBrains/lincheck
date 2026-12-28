// STUB (not upstream): android.os.Handler, only so that Engine's constructor can create its ResourceRecycler
// (ResourceRecycler.java:11-12). ResourceRecycler.recycle is never called on the tested paths (the tests take the
// evicted resource out of the memory cache and recycle it themselves); obtainMessage throws so that a call would show.
package android.os;

public class Handler {
    public interface Callback {
        boolean handleMessage(Message msg);
    }

    public Handler(Looper looper, Callback callback) {
    }

    public final Message obtainMessage(int what, Object obj) {
        throw new UnsupportedOperationException("android.os.Handler stub: not used by these tests");
    }
}

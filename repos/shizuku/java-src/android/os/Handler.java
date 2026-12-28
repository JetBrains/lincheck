package android.os;

import java.util.ArrayList;
import java.util.List;

/**
 * Stub of android.os.Handler: post() appends the runnable to a queue under the handler's monitor (the real
 * MessageQueue is synchronized as well) and returns; nothing runs until a test calls runPendingStub(),
 * which plays the role of the handler's looper thread.
 */
public class Handler {
    private final List<Runnable> queue = new ArrayList<>();

    public Handler() {
    }

    public Handler(Looper looper) {
    }

    public final boolean post(Runnable r) {
        synchronized (this) {
            queue.add(r);
        }
        return true;
    }

    public final boolean postDelayed(Runnable r, long delayMillis) {
        return post(r);
    }

    public final void removeCallbacks(Runnable r) {
        synchronized (this) {
            queue.removeIf(x -> x == r);
        }
    }

    public final boolean hasCallbacks(Runnable r) {
        synchronized (this) {
            for (Runnable x : queue) {
                if (x == r) return true;
            }
            return false;
        }
    }

    /** Stub only: runs the queued runnables in posting order, in the calling thread, and returns how many ran. */
    public final int runPendingStub() {
        List<Runnable> batch;
        synchronized (this) {
            batch = new ArrayList<>(queue);
            queue.clear();
        }
        for (Runnable r : batch) {
            r.run();
        }
        return batch.size();
    }
}

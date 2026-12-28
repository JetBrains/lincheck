package android.os;

import java.util.ArrayList;

/**
 * FAKE of android.os.Looper: the main looper is a queue of posted runnables that the tests run on their
 * "main thread" (the post part of a scenario) with {@link #runPending()}, as Android's main thread runs the
 * messages of its queue one by one. runPending, clearPending and pendingCount are not Android API.
 */
public final class Looper {
    private static final Looper MAIN = new Looper();
    private final ArrayList<Runnable> queue = new ArrayList<>();

    private Looper() {
    }

    public static Looper getMainLooper() {
        return MAIN;
    }

    void enqueue(Runnable r) {
        synchronized (queue) {
            queue.add(r);
        }
    }

    /** Runs the posted runnables in posting order, including those they post; returns how many ran. */
    public int runPending() {
        int ran = 0;
        while (true) {
            Runnable next;
            synchronized (queue) {
                if (queue.isEmpty()) return ran;
                next = queue.remove(0);
            }
            next.run();
            ran++;
        }
    }

    public void clearPending() {
        synchronized (queue) {
            queue.clear();
        }
    }

    public int pendingCount() {
        synchronized (queue) {
            return queue.size();
        }
    }
}

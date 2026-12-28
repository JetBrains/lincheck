package android.os;

import java.util.ArrayDeque;

/**
 * Test fake of {@code android.os.Looper}, not Android's implementation: only the members that
 * {@code com.airbnb.lottie.LottieTask} uses, plus two test hooks.
 * <p>
 * The main looper is a FIFO message queue owned by the thread that called {@link #prepareMainLooperForTest()}.
 * As on Android, {@link Handler#post(Runnable)} appends a message from any thread, and only the main thread runs
 * the messages, one at a time and in order, when the test calls {@link #runPendingForTest()} on it.
 * {@link #myLooper()} returns the main looper on the main thread and {@code null} on every other thread
 * (none of the test's other threads has a looper).
 */
public final class Looper {
    private static volatile Looper mainLooper;

    private final Thread thread;
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();

    private Looper(Thread thread) {
        this.thread = thread;
    }

    /** Makes the calling thread the main thread, with a fresh and empty message queue. */
    public static Looper prepareMainLooperForTest() {
        Looper looper = new Looper(Thread.currentThread());
        mainLooper = looper;
        return looper;
    }

    public static Looper getMainLooper() {
        return mainLooper;
    }

    public static Looper myLooper() {
        Looper main = mainLooper;
        return main != null && main.thread == Thread.currentThread() ? main : null;
    }

    synchronized void enqueue(Runnable message) {
        queue.addLast(message);
    }

    /** Runs the queued messages in order, as the main thread's loop does; returns how many ran. */
    public int runPendingForTest() {
        if (Thread.currentThread() != thread) {
            throw new IllegalStateException("only the main thread runs the main looper's messages");
        }
        int ran = 0;
        while (true) {
            Runnable message;
            synchronized (this) {
                message = queue.pollFirst();
            }
            if (message == null) {
                return ran;
            }
            message.run();
            ran++;
        }
    }
}

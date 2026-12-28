package android.net;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.concurrent.locks.LockSupport;

/**
 * Stub of AOSP android.net.LocalServerSocket for the TrafficMonitor tests.
 * accept() returns the client that the test connected with huntConnect, and otherwise blocks
 * (parks), as accept() of a server socket blocks until a client connects. It never fails.
 * huntConnect and huntReset are test hooks, not AOSP API.
 */
public class LocalServerSocket implements Closeable {
    private static volatile LocalSocket huntPending;

    public LocalServerSocket(FileDescriptor fd) throws IOException { }

    public LocalSocket accept() throws IOException {
        while (true) {
            LocalSocket client = huntPending;
            if (client != null) {
                huntPending = null;
                return client;
            }
            LockSupport.park();
        }
    }

    @Override
    public void close() throws IOException { }

    /** A client (ss-local) connects: the listener thread blocked in accept() wakes up and gets it. */
    public static void huntConnect(LocalSocket client, Thread listener) {
        huntPending = client;
        LockSupport.unpark(listener);
    }

    /** Forgets a client left over from an earlier execution. */
    public static void huntReset() {
        huntPending = null;
    }
}

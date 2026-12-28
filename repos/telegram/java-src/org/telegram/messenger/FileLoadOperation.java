// FAKE (bug hunt): not upstream code. A download whose progress the test controls, standing in for Telegram's
// FileLoadOperation (FileLoadOperation.java, ~2800 lines, network and files). The real class does both of the things
// below on one serial thread, Utilities.stageQueue: getDownloadedLengthFromOffset posts the length query there and
// waits for it (FileLoadOperation.java:770-791); a downloaded part is recorded and the stream listeners are told in one
// stageQueue task (addPart -> notifyStreamListeners, lines 678 and 687-693). This fake serialises the same two steps
// with its monitor instead of a thread. Nothing in it waits.
package org.telegram.messenger;

import java.io.File;
import java.util.ArrayList;

public class FileLoadOperation {
    private long downloadedBytes;                                         // guarded by this
    private final ArrayList<FileLoadOperationStream> streamListeners = new ArrayList<>(); // guarded by this

    synchronized void addStreamListener(FileLoadOperationStream stream) {
        if (!streamListeners.contains(stream)) {
            streamListeners.add(stream);
        }
    }

    protected synchronized void removeStreamListener(final FileLoadOperationStream operation) {
        streamListeners.remove(operation);
    }

    /** Bytes available from offset (at most length), and 0: the file is never finished here. */
    protected synchronized long[] getDownloadedLengthFromOffset(final long offset, final long length) {
        long available = Math.max(0, Math.min(downloadedBytes - offset, length));
        return new long[]{available, 0};
    }

    /** Test hook: the next bytes of the file arrive; every stream listener is told, as notifyStreamListeners does. */
    public synchronized void dataArrived(long bytes) {
        downloadedBytes += bytes;
        for (int a = 0; a < streamListeners.size(); a++) {
            streamListeners.get(a).newDataAvailable();
        }
    }

    public boolean isPaused() {
        return false;
    }

    protected File getCacheFileFinal() {
        return null;
    }
}

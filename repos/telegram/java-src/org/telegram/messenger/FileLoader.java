// STUB (bug hunt): not upstream code. Telegram's FileLoader (FileLoader.java, ~2000 lines, Android, network) reduced
// to the members AccountInstance and AnimatedFileDrawableStream name. loadStreamFile registers the stream with the
// test's fake operation and returns it, as the real one does on fileLoaderQueue (FileLoader.java:1186-1195,
// FileLoadOperation.setStream adds the stream to streamListeners); the video bookkeeping calls do nothing.
package org.telegram.messenger;

import org.telegram.tgnet.TLRPC;

public class FileLoader {
    private static final FileLoader INSTANCE = new FileLoader();

    /** The operation every loadStreamFile call returns; set by the test before it creates a stream. */
    public static FileLoadOperation streamOperation;

    public static FileLoader getInstance(int num) {
        return INSTANCE;
    }

    protected FileLoadOperation loadStreamFile(final FileLoadOperationStream stream, final TLRPC.Document document, final ImageLocation location, final Object parentObject, final long offset, final boolean priority, int loadingPriority) {
        return loadStreamFile(stream, document, location, parentObject, offset, priority, loadingPriority, document == null ? 1 : 0);
    }

    protected FileLoadOperation loadStreamFile(final FileLoadOperationStream stream, final TLRPC.Document document, final ImageLocation location, final Object parentObject, final long offset, final boolean priority, int loadingPriority, int cacheType) {
        FileLoadOperation operation = streamOperation;
        operation.addStreamListener(stream);
        return operation;
    }

    public void setLoadingVideo(TLRPC.Document document, boolean player, boolean schedule) {
    }

    public void removeLoadingVideo(TLRPC.Document document, boolean player, boolean schedule) {
    }

    public void cancelLoadFile(TLRPC.Document document) {
    }

    public void cancelLoadFile(TLRPC.FileLocation location, String ext) {
    }
}

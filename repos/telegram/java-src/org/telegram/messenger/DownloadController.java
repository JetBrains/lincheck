// STUB (bug hunt): not upstream code. getInstance is also named by AccountInstance; isDownloading is used by
// AnimatedFileDrawableStream.cancel only for a MessageObject parent, which the tests never pass.
package org.telegram.messenger;

public class DownloadController {
    private static final DownloadController INSTANCE = new DownloadController();

    public static DownloadController getInstance(int num) {
        return INSTANCE;
    }

    public boolean isDownloading(int messageId) {
        return false;
    }
}

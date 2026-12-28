// STUB (not upstream): the part of org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHelper that
// SeekbarPreviewThumbnailHolder uses. The constants are the upstream values (SeekbarPreviewThumbnailHelper.java:44-48);
// the preference lookup returns the upstream default, HIGH_QUALITY (line 63), instead of reading SharedPreferences.
package org.schabi.newpipe.player.seekbarpreview;

import android.content.Context;

public final class SeekbarPreviewThumbnailHelper {
    private SeekbarPreviewThumbnailHelper() {
    }

    public @interface SeekbarPreviewThumbnailType {
        int HIGH_QUALITY = 0;
        int LOW_QUALITY = 1;
        int NONE = 2;
    }

    @SeekbarPreviewThumbnailType
    public static int getSeekbarPreviewThumbnailType(final Context context) {
        return SeekbarPreviewThumbnailType.HIGH_QUALITY;
    }
}

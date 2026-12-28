// FAKE (not upstream): org.schabi.newpipe.util.image.CoilHelper (CoilHelper.kt, a Kotlin object that downloads an image
// with Coil over the network). The fake "downloads" every URL instantly as a Bitmap that remembers its URL.
package org.schabi.newpipe.util.image;

import android.content.Context;
import android.graphics.Bitmap;

public final class CoilHelper {
    public static final CoilHelper INSTANCE = new CoilHelper();

    private CoilHelper() {
    }

    public Bitmap loadBitmapBlocking(Context context, String url) {
        return new Bitmap(url);
    }
}

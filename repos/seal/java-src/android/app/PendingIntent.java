// Compile-only stub of android.app.PendingIntent (used on the download success path, never run by the tests).
// FLAG_IMMUTABLE has the AOSP value.
package android.app;

import android.content.Context;
import android.content.Intent;

public final class PendingIntent {
    public static final int FLAG_IMMUTABLE = 1 << 26;

    public static PendingIntent getActivity(Context context, int requestCode, Intent intent, int flags) {
        throw new UnsupportedOperationException("stub");
    }
}

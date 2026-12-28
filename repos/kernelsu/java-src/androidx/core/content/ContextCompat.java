package androidx.core.content;

import android.content.Context;
import android.content.Intent;
import java.util.ArrayList;
import java.util.List;

/**
 * FAKE of androidx.core.content.ContextCompat: startForegroundService records the intent instead of starting
 * DownloadService. The tests play the service: they complete exactly the downloads whose intent was started,
 * as DownloadService only learns about a download from its intent. drainStarted and clearStarted are not
 * androidx API.
 */
public final class ContextCompat {
    private static final ArrayList<Intent> STARTED = new ArrayList<>();

    private ContextCompat() {
    }

    public static void startForegroundService(Context context, Intent intent) {
        synchronized (STARTED) {
            STARTED.add(intent);
        }
    }

    /** Returns and forgets the intents started since the last call. */
    public static List<Intent> drainStarted() {
        synchronized (STARTED) {
            List<Intent> result = new ArrayList<>(STARTED);
            STARTED.clear();
            return result;
        }
    }

    public static void clearStarted() {
        synchronized (STARTED) {
            STARTED.clear();
        }
    }
}

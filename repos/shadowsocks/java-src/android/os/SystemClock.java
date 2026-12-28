package android.os;

/**
 * Manual clock in place of AOSP android.os.SystemClock: elapsedRealtime() returns the time the test set last.
 * TrafficMonitor.requestUpdate reads it (TrafficMonitor.kt:65) and does nothing when it has not moved (line 69).
 * huntSet is a test hook, not AOSP API.
 */
public final class SystemClock {
    private static long huntNow;

    private SystemClock() { }

    public static long elapsedRealtime() { return huntNow; }

    public static void huntSet(long millis) { huntNow = millis; }
}

package android.os;

/**
 * HUNT STUB of android.os.SystemClock. In the tested code (SabrLivePrefetcher.Fetch.load, lines 197 and 216) the clock only
 * measures the load time for a log message, so a constant is enough and keeps the runs deterministic.
 */
public final class SystemClock {
  private SystemClock() {}

  public static long elapsedRealtime() {
    return 1_000_000L;
  }
}

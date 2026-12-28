package android.os;

/** HUNT STUB of android.os.Looper for Assertions.checkMainThread, which the tests never call. */
public final class Looper {
  private Looper() {}

  public static Looper myLooper() {
    return null;
  }

  public static Looper getMainLooper() {
    return null;
  }
}

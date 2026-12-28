package android.text;

/** HUNT STUB of android.text.TextUtils: isEmpty only. */
public final class TextUtils {
  private TextUtils() {}

  public static boolean isEmpty(CharSequence str) {
    return str == null || str.length() == 0;
  }
}

package android.text;

/** Stub of android.text.TextUtils (referenced by classes the tests do not use). */
public final class TextUtils {
    private TextUtils() {
    }

    public static boolean isEmpty(CharSequence s) {
        return s == null || s.length() == 0;
    }
}

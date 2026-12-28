package android.text;

/**
 * Test stub with Android's semantics for the two methods the tested code may call (Assertions.checkNotEmpty,
 * MimeTypes, Log). Shadows the class of the Android API stub jar, whose methods throw "Stub!".
 */
public final class TextUtils {
    private TextUtils() {}

    public static boolean isEmpty(CharSequence s) {
        return s == null || s.length() == 0;
    }

    public static boolean equals(CharSequence a, CharSequence b) {
        if (a == b) return true;
        return a != null && b != null && a.toString().equals(b.toString());
    }
}

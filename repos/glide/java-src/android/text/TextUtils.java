// STUB (not upstream): android.text.TextUtils.isEmpty, with the framework's semantics (null or length 0).
// Used by Glide's Preconditions.checkNotEmpty, GlideUrl and Option; no coordination depends on it.
package android.text;

public final class TextUtils {
    private TextUtils() {
    }

    public static boolean isEmpty(CharSequence str) {
        return str == null || str.length() == 0;
    }
}

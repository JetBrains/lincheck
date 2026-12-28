package android.util;

/** STUB of android.util.Base64 over java.util.Base64; the tested scenarios never encode or decode. */
public final class Base64 {
    public static final int DEFAULT = 0;
    public static final int NO_WRAP = 2;

    private Base64() {
    }

    public static byte[] decode(String str, int flags) {
        return java.util.Base64.getMimeDecoder().decode(str);
    }

    public static String encodeToString(byte[] input, int offset, int len, int flags) {
        byte[] slice = java.util.Arrays.copyOfRange(input, offset, offset + len);
        return java.util.Base64.getEncoder().encodeToString(slice);
    }
}

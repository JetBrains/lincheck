package android.net;

/**
 * Test stub, not Android's implementation: an immutable holder of the URI string. The tested code uses a URI only as an
 * opaque identifier (it is parsed from a string, turned back into the cache key with toString() and compared with
 * equals()), never to reach a resource. Shadows the class of the Android API stub jar (zz-android-4.1.1.4.jar), whose
 * methods all throw "Stub!".
 */
public final class Uri {
    public static final Uri EMPTY = new Uri("");

    private final String uriString;

    private Uri(String uriString) {
        this.uriString = uriString;
    }

    public static Uri parse(String uriString) {
        if (uriString == null) throw new NullPointerException("uriString");
        return new Uri(uriString);
    }

    public String getScheme() {
        int colon = uriString.indexOf(':');
        return colon < 0 ? null : uriString.substring(0, colon);
    }

    @Override public boolean equals(Object o) {
        return o instanceof Uri && ((Uri) o).uriString.equals(uriString);
    }

    @Override public int hashCode() {
        return uriString.hashCode();
    }

    @Override public String toString() {
        return uriString;
    }
}

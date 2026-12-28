// STUB (not upstream): android.net.Uri.encode, only for GlideUrl.toStringUrl(). It returns the input unchanged,
// which is what the framework returns for the URL the tests use ("https://example.com/a.png": letters, digits
// and the allowed characters ":/." only). The result is only handed to the tests' fake Cronet request factory.
package android.net;

public final class Uri {
    private Uri() {
    }

    public static String encode(String s, String allow) {
        return s;
    }
}

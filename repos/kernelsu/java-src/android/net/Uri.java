package android.net;

/** STUB of android.net.Uri: an opaque value carried by DownloadManager to the completion callbacks. */
public abstract class Uri {
    public static Uri parse(String uriString) {
        return new StringUri(uriString);
    }

    private static final class StringUri extends Uri {
        private final String uriString;

        StringUri(String uriString) {
            this.uriString = uriString;
        }

        @Override
        public String toString() {
            return uriString;
        }
    }
}

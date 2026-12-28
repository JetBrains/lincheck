package android.net;

/** HUNT STUB of android.net.Uri: a string holder (DataSpec and SabrLivePrefetcher only store and return it). */
public final class Uri {
  public static final Uri EMPTY = new Uri("");
  private final String value;

  private Uri(String value) {
    this.value = value;
  }

  public static Uri parse(String value) {
    return new Uri(value);
  }

  public String getHost() {
    return java.net.URI.create(value).getHost();
  }

  @Override
  public String toString() {
    return value;
  }
}

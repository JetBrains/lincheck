// STUB (not upstream): android.graphics.Bitmap as an immutable value that remembers the URL of the storyboard image it
// was cut from, so that a test can tell which video a seekbar preview frame belongs to (toString() returns the URL).
// Only the members SeekbarPreviewThumbnailHolder.createBitmapSupplier uses (lines 168-195): a 1000x1000 image is never
// recycled, and createBitmap returns a new Bitmap for the cut-out region.
package android.graphics;

public final class Bitmap {
    public enum Config { ARGB_8888 }

    private final String source;

    public Bitmap(String source) {
        this.source = source;
    }

    public boolean isRecycled() {
        return false;
    }

    public int getWidth() {
        return 1000;
    }

    public int getHeight() {
        return 1000;
    }

    public static Bitmap createBitmap(Bitmap source, int x, int y, int width, int height) {
        return new Bitmap(source.source);
    }

    public Bitmap copy(Config config, boolean isMutable) {
        return new Bitmap(source);
    }

    @Override
    public String toString() {
        return source;
    }
}

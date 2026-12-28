// Compile-only stub of android.content.Context: DownloaderV2Impl calls getString() only on the success
// paths of its worker coroutines, which the tests never run.
package android.content;

public abstract class Context {
    public abstract String getString(int resId);
}

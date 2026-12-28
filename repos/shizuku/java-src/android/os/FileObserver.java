package android.os;

/**
 * Stub of android.os.FileObserver for the bug hunt. The real class watches a path with inotify and calls
 * onEvent() on a special FileObserver thread; here startWatching()/stopWatching() only record whether the
 * observer is watching, so a test can see which observers still hold a watch. No thread is started.
 */
public abstract class FileObserver {
    public static final int ACCESS = 0x00000001;
    public static final int MODIFY = 0x00000002;
    public static final int ATTRIB = 0x00000004;
    public static final int CLOSE_WRITE = 0x00000008;
    public static final int CLOSE_NOWRITE = 0x00000010;
    public static final int OPEN = 0x00000020;
    public static final int MOVED_FROM = 0x00000040;
    public static final int MOVED_TO = 0x00000080;
    public static final int CREATE = 0x00000100;
    public static final int DELETE = 0x00000200;
    public static final int DELETE_SELF = 0x00000400;
    public static final int MOVE_SELF = 0x00000800;
    public static final int ALL_EVENTS = 0x00000fff;

    private volatile boolean watching;

    @Deprecated
    public FileObserver(String path) {
        this(path, ALL_EVENTS);
    }

    @Deprecated
    public FileObserver(String path, int mask) {
    }

    public void startWatching() {
        watching = true;
    }

    public void stopWatching() {
        watching = false;
    }

    public abstract void onEvent(int event, String path);

    /** Stub only: whether startWatching() was called and stopWatching() was not called after it. */
    public boolean isWatchingStub() {
        return watching;
    }
}

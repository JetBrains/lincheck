// STUB, not upstream: libsu 6.0.0 FileSystemManager. getRemote(binder) wraps the binder it is given,
// so a test can tell which connection a FileSystemManager came from.
package com.topjohnwu.superuser.nio;

import android.os.Binder;
import android.os.IBinder;

public abstract class FileSystemManager {
    public static final class Local extends FileSystemManager {}

    public static final class Remote extends FileSystemManager {
        public final IBinder binder;
        Remote(IBinder binder) { this.binder = binder; }
    }

    public static FileSystemManager getLocal() { return new Local(); }
    public static FileSystemManager getRemote(IBinder binder) { return new Remote(binder); }
    public static IBinder getService() { return new Binder(); }
}

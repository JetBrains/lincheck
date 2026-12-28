package android.os;

import java.io.FileDescriptor;

/** Stub of android.os.ParcelFileDescriptor (referenced by ShizukuRemoteProcess, which the tests do not use). */
public class ParcelFileDescriptor {
    private final FileDescriptor fd = new FileDescriptor();

    public FileDescriptor getFileDescriptor() {
        return fd;
    }

    public static class AutoCloseInputStream extends java.io.FileInputStream {
        public AutoCloseInputStream(ParcelFileDescriptor pfd) {
            super(pfd.getFileDescriptor());
        }
    }

    public static class AutoCloseOutputStream extends java.io.FileOutputStream {
        public AutoCloseOutputStream(ParcelFileDescriptor pfd) {
            super(pfd.getFileDescriptor());
        }
    }
}

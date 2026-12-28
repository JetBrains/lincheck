package android.os;

import java.io.File;
import java.io.FileNotFoundException;

/** Stub of android.os.ParcelFileDescriptor: compile-only (remote files are not tested). */
public class ParcelFileDescriptor {
    public static final int MODE_READ_ONLY = 0x10000000;
    public static final int MODE_READ_WRITE = 0x30000000;
    public static final int MODE_CREATE = 0x08000000;

    public static ParcelFileDescriptor open(File file, int mode) throws FileNotFoundException {
        throw new UnsupportedOperationException("android.os.ParcelFileDescriptor stub");
    }
}

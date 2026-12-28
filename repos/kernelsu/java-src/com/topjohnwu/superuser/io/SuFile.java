package com.topjohnwu.superuser.io;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * STUB of libsu's SuFile (a File whose operations run through a root shell): the extra methods FileInterface
 * calls. FileInterface compiles against it but no test runs it.
 */
public class SuFile extends File {
    public SuFile(String pathname) {
        super(pathname);
    }

    public boolean deleteRecursive() { throw new UnsupportedOperationException("stub"); }
    public boolean isBlock() { throw new UnsupportedOperationException("stub"); }
    public boolean isCharacter() { throw new UnsupportedOperationException("stub"); }
    public boolean isSymlink() { throw new UnsupportedOperationException("stub"); }
    public boolean createNewSymlink(String target) { throw new UnsupportedOperationException("stub"); }
    public boolean createNewLink(String existing) { throw new UnsupportedOperationException("stub"); }
    public boolean clear() { throw new UnsupportedOperationException("stub"); }

    public InputStream newInputStream() {
        return FakeSuFiles.register(new FakeSuFiles.FakeInputStream());
    }

    public OutputStream newOutputStream(boolean append) {
        return FakeSuFiles.register(new FakeSuFiles.FakeOutputStream());
    }
}

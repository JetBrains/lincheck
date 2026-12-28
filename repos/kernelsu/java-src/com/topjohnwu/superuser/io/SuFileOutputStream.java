package com.topjohnwu.superuser.io;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.OutputStream;

/** STUB of libsu's SuFileOutputStream: open() hands out a fake stream recorded by FakeSuFiles. */
public final class SuFileOutputStream {
    private SuFileOutputStream() {
    }

    public static OutputStream open(String path) throws FileNotFoundException {
        return FakeSuFiles.register(new FakeSuFiles.FakeOutputStream());
    }

    public static OutputStream open(File file) throws FileNotFoundException {
        return FakeSuFiles.register(new FakeSuFiles.FakeOutputStream());
    }

    public static OutputStream open(File file, boolean append) throws FileNotFoundException {
        return FakeSuFiles.register(new FakeSuFiles.FakeOutputStream());
    }
}

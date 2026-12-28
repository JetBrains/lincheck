package com.topjohnwu.superuser.io;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.InputStream;

/** STUB of libsu's SuFileInputStream: open() hands out a fake stream recorded by FakeSuFiles. */
public final class SuFileInputStream {
    private SuFileInputStream() {
    }

    public static InputStream open(String path) throws FileNotFoundException {
        return FakeSuFiles.register(new FakeSuFiles.FakeInputStream());
    }

    public static InputStream open(File file) throws FileNotFoundException {
        return FakeSuFiles.register(new FakeSuFiles.FakeInputStream());
    }
}

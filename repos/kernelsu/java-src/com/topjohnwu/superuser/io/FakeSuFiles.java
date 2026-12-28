package com.topjohnwu.superuser.io;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;

/**
 * FAKE (not libsu API): the libsu stubs of this package open no real file. Each open hands out a fake handle
 * that only remembers whether it was closed, and is recorded here, so that a test can count the handles that
 * were opened and never closed.
 */
public final class FakeSuFiles {
    private static final ArrayList<Handle> OPENED = new ArrayList<>();

    private FakeSuFiles() {
    }

    /** A fake file handle. */
    public interface Handle {
        boolean isClosed();
    }

    static <T extends Handle> T register(T handle) {
        synchronized (OPENED) {
            OPENED.add(handle);
        }
        return handle;
    }

    /** Number of handles opened since the last reset. */
    public static int opened() {
        synchronized (OPENED) {
            return OPENED.size();
        }
    }

    /** Number of handles opened since the last reset and not closed. */
    public static int unclosed() {
        synchronized (OPENED) {
            int n = 0;
            for (Handle h : OPENED) if (!h.isClosed()) n++;
            return n;
        }
    }

    public static void reset() {
        synchronized (OPENED) {
            OPENED.clear();
        }
    }

    static final class FakeInputStream extends InputStream implements Handle {
        private volatile boolean closed;

        @Override
        public int read() throws IOException {
            if (closed) throw new IOException("Stream closed");
            return -1;
        }

        @Override
        public int available() throws IOException {
            if (closed) throw new IOException("Stream closed");
            return 0;
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }

    static final class FakeOutputStream extends OutputStream implements Handle {
        private volatile boolean closed;

        @Override
        public void write(int b) throws IOException {
            if (closed) throw new IOException("Stream closed");
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }
}

package android.net;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Stub of AOSP android.net.LocalSocket with the members LocalSocketListener and TrafficMonitor use.
 * The listening socket that LocalSocketListener binds (LocalSocketListener.kt:40-43) is never connected;
 * the tests subclass this class as the connection from ss-local that carries one stat report.
 */
public class LocalSocket implements Closeable {
    public LocalSocket() { }

    public void bind(LocalSocketAddress bindpoint) throws IOException { }

    /** No descriptor: LocalSocketListener.shutdown skips Os.shutdown on null (line 71). The tests never call it. */
    public FileDescriptor getFileDescriptor() { return null; }

    public InputStream getInputStream() throws IOException { throw new IOException("stub: not connected"); }

    public OutputStream getOutputStream() throws IOException { throw new IOException("stub: not connected"); }

    @Override
    public void close() throws IOException { }
}

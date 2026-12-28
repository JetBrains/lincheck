package android.bluetooth;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Fake of android.bluetooth.BluetoothSocket (a connected L2CAP socket): the streams are given by the test.
 * ATTManagerv2 uses getInputStream/getOutputStream/close; AACPManager uses isConnected/getOutputStream.
 */
public final class BluetoothSocket implements Closeable {
    private final InputStream in;
    private final OutputStream out;
    private boolean closed;

    public BluetoothSocket(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    public InputStream getInputStream() throws IOException { return in; }
    public OutputStream getOutputStream() throws IOException { return out; }
    public boolean isConnected() { return !closed; }
    public void connect() throws IOException {}
    @Override public void close() throws IOException { closed = true; }
}

package android.system;

import java.net.SocketException;

/** Compile stub of AOSP android.system.ErrnoException (used only in LocalSocketListener.shutdown, never called). */
public final class ErrnoException extends Exception {
    public final int errno;

    public ErrnoException(String functionName, int errno) {
        super(functionName);
        this.errno = errno;
    }

    public SocketException rethrowAsSocketException() throws SocketException {
        throw new SocketException(getMessage());
    }
}

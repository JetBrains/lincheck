package io.floci.core.storage;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * A store could not write: a change could not be committed to its file or log, or
 * {@link StorageBackend#checkpoint()} could not make the store's current contents survive a process crash. Every
 * write failure of the file storages is one, so an emulator maps a single type to its error response.
 *
 * <p>It is an {@link UncheckedIOException}, so code that catches those around storage calls keeps catching it. Its
 * {@linkplain #getCause() cause} is always an {@link IOException}: a cause that is not one (a Jackson
 * serialization failure, say) is wrapped in one, and a failure with no cause gets one carrying its message.
 */
public class StorageException extends UncheckedIOException {

    private static final long serialVersionUID = 1L;

    public StorageException(String message, Throwable cause) {
        super(message, asIOException(message, cause));
    }

    /** A failure with no underlying exception, such as a write to a store whose log is closed. */
    public StorageException(String message) {
        super(message, new IOException(message));
    }

    private static IOException asIOException(String message, Throwable cause) {
        if (cause instanceof IOException io) {
            return io;
        }
        if (cause == null) {
            return new IOException(message);
        }
        return new IOException(cause.getMessage(), cause);
    }
}

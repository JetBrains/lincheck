package io.floci.aws.core.common;

/**
 * Hunt stub of floci's request-scoped bean: only the getter AccountAwareStorageBackend calls.
 * AccountAwareStorageBackend.inMemory passes no request context, so the tests never call it.
 */
public class RequestContext {
    public String getAccountId() {
        throw new UnsupportedOperationException("hunt stub");
    }
}

package io.floci.core.storage;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * The scope of the current call (the account, project or tenancy a request addresses), for a
 * {@link ScopedStorageBackend}; an emulator that keeps Regions apart inside a scope can supply the Region the same
 * way. The emulator adapts its own request context to it, so storage depends on no request type.
 */
@FunctionalInterface
public interface ScopeSupplier {

    /**
     * The scope of the current call; never null, except from an {@link #orElse} supplier with no fallback outside
     * a scope.
     */
    String currentScope();

    /** Always {@code scope}. */
    static ScopeSupplier fixed(String scope) {
        Objects.requireNonNull(scope, "scope");
        return () -> scope;
    }

    /**
     * What {@code scope} gives, or {@code fallback} when it gives null, as it does outside a request (a startup
     * step, a background worker). A null {@code fallback} means there is no default scope (an emulator whose
     * configured default is unset): outside a scope the supplier then gives null, which a
     * {@link ScopedStorageBackend} passes to its {@link ScopeKeyCodec} as it is, so a codec that writes
     * {@code scope + "/"} stores the key under {@code null/}.
     */
    static ScopeSupplier orElse(Supplier<String> scope, String fallback) {
        Objects.requireNonNull(scope, "scope");
        if (fallback == null) {
            return scope::get;
        }
        return () -> {
            String current = scope.get();
            return current != null ? current : fallback;
        };
    }
}

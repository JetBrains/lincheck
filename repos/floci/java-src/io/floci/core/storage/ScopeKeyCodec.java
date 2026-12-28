package io.floci.core.storage;

import java.util.Optional;

/**
 * How an emulator writes a scope (an account, a project, a tenancy) into the keys of a
 * {@link ScopedStorageBackend}, and how it reads the keys it stored before it had scopes. An emulator that keeps
 * Regions apart inside a scope builds that view on the same codec shape. Each emulator supplies its own, with the exact format its users already have on disk.
 *
 * <p>Every format is a prefix: the stored key of {@code key} in {@code scope} is {@code prefix(scope) + key}, and a
 * key of {@code scope} is any stored key that starts with {@code prefix(scope)}. {@link #scopeOf} answers the
 * opposite question for a stored key on its own, for reads that span every scope, so it may be stricter than the
 * prefix (a store may hold keys whose first segment is not a scope at all).
 */
public interface ScopeKeyCodec {

    /** The prefix every stored key of {@code scope} starts with, separator included. */
    String prefix(String scope);

    /**
     * The scope {@code storedKey} belongs to, read from its shape alone; empty for a key that carries no scope
     * (one written before the emulator scoped its keys).
     */
    Optional<String> scopeOf(String storedKey);

    /**
     * Whether a {@link ScopedStorageBackend#get} that misses {@code key} in the current scope reads {@code key}
     * as a stored key written before scoping and, when it is there, moves it into the current scope. Default:
     * no.
     */
    default boolean migratesOnRead(String key) {
        return false;
    }

    /**
     * Whether reads across every scope report a stored key without a scope as an entry of the default scope,
     * under the stored key itself. When not, they skip such keys. Default: they skip them.
     */
    default boolean legacyInDefaultScope() {
        return false;
    }
}

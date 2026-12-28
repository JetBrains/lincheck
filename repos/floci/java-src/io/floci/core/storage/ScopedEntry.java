package io.floci.core.storage;

/**
 * A stored value with the scope that holds it and its key in that scope, as reads across every scope report it.
 *
 * @param <V> the value type
 */
public record ScopedEntry<V>(String scope, String key, V value) {
}

package io.floci.core.storage;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Generic storage abstraction for the Floci emulators.
 *
 * <p>A write the file backends of this package report as failed (any write to a write-ahead log, an
 * {@link #apply}, a {@link #checkpoint()}) throws a {@link StorageException}, an {@code UncheckedIOException}.
 *
 * @param <K> the key type
 * @param <V> the value type
 */
public interface StorageBackend<K, V> {

    void put(K key, V value);

    /**
     * Stores several entries as one logical write, not as one atomic change: a reader, or a crash, may see some of
     * them and not others. Backends that can write a group more cheaply override it (one file write for persistent
     * storage, one buffer of records for the WAL). For a change that must be seen whole, use {@link #apply}.
     */
    default void putAll(Map<K, V> entries) {
        entries.forEach(this::put);
    }

    /**
     * Stores the entries as one batch: {@code apply(StorageBatch.puts(entries))}. Callers must not mutate values
     * already stored here. Kept beside {@link #apply} for the emulators that grew up with this name.
     */
    default void putAllAtomically(Map<K, V> entries) {
        apply(StorageBatch.puts(entries));
    }

    Optional<V> get(K key);

    void delete(K key);

    /**
     * Removes the keys as one batch: {@code apply(StorageBatch.deletes(keys))}. Kept beside {@link #apply} for the
     * emulators that grew up with this name.
     */
    default void deleteAllAtomically(Set<K> keys) {
        apply(StorageBatch.deletes(keys));
    }

    /**
     * Applies the batch as one change: readers of this backend see all of it or none of it, and where
     * the backend's on-disk format has a batch record, a reload sees all of it or none of it too.
     * Deletes run before puts. An empty batch changes no entries. The default throws
     * {@link UnsupportedOperationException} without changing any entries; every backend in this
     * package overrides it.
     */
    default void apply(StorageBatch<K, V> batch) {
        throw new UnsupportedOperationException(batch.puts().isEmpty() && !batch.deletes().isEmpty()
                ? "Atomic deletions are not supported by this backend"
                : "Atomic batches are not supported by this backend");
    }

    /**
     * Return a new mutable list of values whose keys pass the filter. Callers may sort,
     * filter, or otherwise mutate the returned list without affecting the underlying store.
     */
    List<V> scan(Predicate<K> keyFilter);

    /** Return all keys in this store. */
    Set<K> keys();

    /** Whether the store holds no entries. */
    default boolean isEmpty() {
        return keys().isEmpty();
    }

    /**
     * A durable boundary: once it returns, the current contents survive a process crash; a failure
     * throws. {@link #flush()} stays best-effort for lifecycle and background use. Default: flush().
     */
    default void checkpoint() {
        flush();
    }

    /** Persist data to disk if applicable. */
    void flush();

    /** Load data from disk on startup. */
    void load();

    /** Clear all data. */
    void clear();
}

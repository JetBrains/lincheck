package io.floci.core.storage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A store of one emulator's scopes (accounts, projects, tenancies) over a single backend: every key is stored under
 * its scope's prefix, as the emulator's {@link ScopeKeyCodec} writes it, so each scope sees only its own entries.
 *
 * <p>The {@link StorageBackend} methods act in the scope of the current call, which the {@link ScopeSupplier}
 * gives. The {@code *In} methods act in a scope the caller names, whatever the current call's, for work outside a
 * request that knows the scope a resource belongs to; {@link #in} is the same as a store. {@link #scopes},
 * {@link #scanEveryScope} and {@link #entriesInEveryScope} read every scope at once. {@link #clear} clears the whole
 * backend, every scope included; {@link #in}'s clears only its scope.
 *
 * <p>Keys stored before the emulator scoped them have no prefix. Where the codec says so, a {@link #get} that
 * misses a key in the current scope reads the key as it was stored before and moves it into the current scope,
 * writing the scoped key before deleting the old one, so a failed write leaves the old entry where it was. The move
 * holds this object's monitor (only a miss pays for it), so two calls from different scopes never both move the same
 * entry. A subclass that moves entries itself must hold the same monitor. No other method moves an entry.
 *
 * <p><b>Default scope.</b> A store may name the scope that owns entries stored before the emulator had scopes, or
 * name none, for an emulator that never attributes such entries to a scope. Only {@link #entriesInEveryScope} and
 * {@link #defaultScope()} read it: without one, {@link #entriesInEveryScope} skips the unscoped entries the codec
 * would report in the default scope (it has no scope to report them under), and {@link #defaultScope()} throws.
 * Everything else, the move of an unscoped entry on a {@link #get} miss and {@link #scanEveryScope} included,
 * behaves the same with or without one.
 *
 * <p>An emulator adds what only it needs (its own migrations, helpers named after its scope) in a subclass, through
 * {@link #delegate}, {@link #codec} and {@link #scopeWritten}.
 *
 * @param <V> the value type
 */
public class ScopedStorageBackend<V> implements StorageBackend<String, V> {

    private final StorageBackend<String, V> delegate;
    private final ScopeKeyCodec codec;
    private final ScopeSupplier currentScope;
    private final Optional<String> defaultScope;

    /**
     * A store with a default scope, or without one when {@code defaultScope} is null.
     *
     * @param delegate     the backend every scope's entries are stored in
     * @param codec        how the emulator writes a scope into a key, and reads keys stored before it had scopes
     * @param currentScope the scope of the current call
     * @param defaultScope the scope that owns entries stored before the emulator had scopes, where the codec
     *                     reports them in reads across every scope; null for none, which makes this the same store
     *                     as {@link #ScopedStorageBackend(StorageBackend, ScopeKeyCodec, ScopeSupplier)} builds
     *                     (an emulator whose configured default is unset)
     */
    public ScopedStorageBackend(StorageBackend<String, V> delegate, ScopeKeyCodec codec, ScopeSupplier currentScope,
                                String defaultScope) {
        this(delegate, codec, currentScope, Optional.ofNullable(defaultScope));
    }

    /**
     * A store without a default scope: no scope owns the entries stored before the emulator had scopes (see the
     * class description for what that changes).
     *
     * @param delegate     the backend every scope's entries are stored in
     * @param codec        how the emulator writes a scope into a key, and reads keys stored before it had scopes
     * @param currentScope the scope of the current call
     */
    public ScopedStorageBackend(StorageBackend<String, V> delegate, ScopeKeyCodec codec, ScopeSupplier currentScope) {
        this(delegate, codec, currentScope, Optional.empty());
    }

    private ScopedStorageBackend(StorageBackend<String, V> delegate, ScopeKeyCodec codec, ScopeSupplier currentScope,
                                 Optional<String> defaultScope) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.currentScope = Objects.requireNonNull(currentScope, "currentScope");
        this.defaultScope = defaultScope;
    }

    // --- the current call's scope ---

    @Override
    public void put(String key, V value) {
        putIn(currentScope(), key, value);
    }

    /** Stores the entries in the current scope, prefixed, as one {@code putAll} of the backend. */
    @Override
    public void putAll(Map<String, V> entries) {
        putAllIn(currentScope(), entries);
    }

    @Override
    public Optional<V> get(String key) {
        String scope = currentScope();
        String scopedKey = codec.prefix(scope) + key;
        Optional<V> result = delegate.get(scopedKey);
        if (result.isPresent() || !codec.migratesOnRead(key)) {
            return result;
        }
        synchronized (this) {
            Optional<V> movedByAnotherCall = delegate.get(scopedKey);
            if (movedByAnotherCall.isPresent()) {
                return movedByAnotherCall;
            }
            result = delegate.get(key);
            if (result.isPresent()) {
                delegate.put(scopedKey, result.get());
                scopeWritten(scope);
                delegate.delete(key);
            }
            return result;
        }
    }

    @Override
    public void delete(String key) {
        deleteIn(currentScope(), key);
    }

    /** Applies the batch in the current scope: both halves are prefixed and applied as one batch of the backend. */
    @Override
    public void apply(StorageBatch<String, V> batch) {
        applyIn(currentScope(), batch);
    }

    @Override
    public List<V> scan(Predicate<String> keyFilter) {
        return scanIn(currentScope(), keyFilter);
    }

    @Override
    public Set<String> keys() {
        return keysIn(currentScope());
    }

    @Override
    public boolean isEmpty() {
        // A backend nothing has written answers without copying its keys.
        if (delegate.isEmpty()) {
            return true;
        }
        String prefix = codec.prefix(currentScope());
        return delegate.keys().stream().noneMatch(stored -> stored.startsWith(prefix));
    }

    @Override
    public void checkpoint() {
        delegate.checkpoint();
    }

    @Override
    public void flush() {
        delegate.flush();
    }

    @Override
    public void load() {
        delegate.load();
    }

    /** Clears the whole backend, every scope's entries and every unscoped one. */
    @Override
    public void clear() {
        delegate.clear();
    }

    /** The scope of the current call. */
    public String currentScope() {
        return currentScope.currentScope();
    }

    /**
     * The scope that owns entries stored before the emulator had scopes.
     *
     * @throws IllegalStateException when this store was built without one; see {@link #hasDefaultScope()}
     */
    public String defaultScope() {
        return defaultScope.orElseThrow(() -> new IllegalStateException("This store has no default scope"));
    }

    /** Whether this store was built with a default scope. */
    public boolean hasDefaultScope() {
        return defaultScope.isPresent();
    }

    // --- a named scope ---

    /** The value of {@code key} in {@code scope}; never moves an entry stored before scoping. */
    public Optional<V> getIn(String scope, String key) {
        return delegate.get(codec.prefix(scope) + key);
    }

    public void putIn(String scope, String key, V value) {
        delegate.put(codec.prefix(scope) + key, value);
        scopeWritten(scope);
    }

    /**
     * Stores the entries in {@code scope}, prefixed, as one {@code putAll} of the backend (not atomic; see
     * {@link StorageBackend#putAll}). An empty map writes nothing.
     */
    public void putAllIn(String scope, Map<String, V> entries) {
        if (entries.isEmpty()) {
            return;
        }
        String prefix = codec.prefix(scope);
        Map<String, V> prefixed = new LinkedHashMap<>();
        entries.forEach((key, value) -> prefixed.put(prefix + key, value));
        delegate.putAll(prefixed);
        scopeWritten(scope);
    }

    public void deleteIn(String scope, String key) {
        delegate.delete(codec.prefix(scope) + key);
    }

    /**
     * Applies the batch in {@code scope}: both halves are prefixed and applied as one batch of the backend, in the
     * caller's order. An empty batch changes nothing and reaches no backend.
     */
    public void applyIn(String scope, StorageBatch<String, V> batch) {
        if (batch.isEmpty()) {
            return;
        }
        String prefix = codec.prefix(scope);
        Map<String, V> puts = new LinkedHashMap<>();
        batch.puts().forEach((key, value) -> puts.put(prefix + key, value));
        Set<String> deletes = new LinkedHashSet<>();
        batch.deletes().forEach(key -> deletes.add(prefix + key));
        delegate.apply(new StorageBatch<>(puts, deletes));
        if (!puts.isEmpty()) {
            scopeWritten(scope);
        }
    }

    /** The values in {@code scope} whose key in that scope {@code keyFilter} accepts. */
    public List<V> scanIn(String scope, Predicate<String> keyFilter) {
        String prefix = codec.prefix(scope);
        return delegate.scan(stored -> stored.startsWith(prefix) && keyFilter.test(stored.substring(prefix.length())));
    }

    /** The keys in {@code scope}, without its prefix. */
    public Set<String> keysIn(String scope) {
        String prefix = codec.prefix(scope);
        return delegate.keys().stream()
                .filter(stored -> stored.startsWith(prefix))
                .map(stored -> stored.substring(prefix.length()))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * {@code scope} as a store of its own, whatever the current call's scope, for work that carries its scope
     * (a message naming its project, a worker acting on a resource's account). Its {@code clear} deletes that
     * scope's entries only.
     */
    public StorageBackend<String, V> in(String scope) {
        Objects.requireNonNull(scope, "scope");
        return new ScopeView(scope);
    }

    // --- every scope ---

    /** The scopes that hold at least one scoped entry, as the codec reads them from the stored keys. */
    public Set<String> scopes() {
        return delegate.keys().stream()
                .map(codec::scopeOf)
                .flatMap(Optional::stream)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The values of every scope whose key in their scope {@code keyFilter} accepts. Entries stored before scoping
     * are included, under their stored key, where the codec reports them in the default scope, and skipped
     * otherwise.
     */
    public List<V> scanEveryScope(Predicate<String> keyFilter) {
        return delegate.scan(stored -> {
            Optional<String> scope = codec.scopeOf(stored);
            if (scope.isPresent()) {
                return keyFilter.test(stored.substring(codec.prefix(scope.get()).length()));
            }
            return codec.legacyInDefaultScope() && keyFilter.test(stored);
        });
    }

    /**
     * The entries of every scope whose key in their scope {@code keyFilter} accepts, each with its scope and key.
     * An entry stored before scoping is reported as the default scope's, under its stored key, where the codec
     * says so and this store has a default scope, and skipped otherwise. Moves nothing.
     */
    public List<ScopedEntry<V>> entriesInEveryScope(Predicate<String> keyFilter) {
        List<ScopedEntry<V>> entries = new ArrayList<>();
        for (String stored : delegate.keys()) {
            Optional<String> scope = codec.scopeOf(stored);
            String owner;
            String key;
            if (scope.isPresent()) {
                owner = scope.get();
                key = stored.substring(codec.prefix(owner).length());
            } else if (codec.legacyInDefaultScope() && defaultScope.isPresent()) {
                owner = defaultScope.get();
                key = stored;
            } else {
                continue;
            }
            if (keyFilter.test(key)) {
                delegate.get(stored).ifPresent(value -> entries.add(new ScopedEntry<>(owner, key, value)));
            }
        }
        return entries;
    }

    // --- for an emulator's own subclass ---

    /** The backend every scope is stored in. Writes through it bypass scoping and {@link #scopeWritten}. */
    protected StorageBackend<String, V> delegate() {
        return delegate;
    }

    protected ScopeKeyCodec codec() {
        return codec;
    }

    /**
     * Called after every write through this store that adds an entry to {@code scope}: a put, a batch with puts, and
     * the move of an entry stored before scoping. Deletes do not call it. Does nothing by default; a subclass that
     * indexes the scopes holding entries overrides it.
     */
    protected void scopeWritten(String scope) {
        // No index by default.
    }

    private final class ScopeView implements StorageBackend<String, V> {

        private final String scope;

        ScopeView(String scope) {
            this.scope = scope;
        }

        @Override
        public void put(String key, V value) {
            putIn(scope, key, value);
        }

        @Override
        public void putAll(Map<String, V> entries) {
            putAllIn(scope, entries);
        }

        @Override
        public Optional<V> get(String key) {
            return getIn(scope, key);
        }

        @Override
        public void delete(String key) {
            deleteIn(scope, key);
        }

        @Override
        public void apply(StorageBatch<String, V> batch) {
            applyIn(scope, batch);
        }

        @Override
        public List<V> scan(Predicate<String> keyFilter) {
            return scanIn(scope, keyFilter);
        }

        @Override
        public Set<String> keys() {
            return keysIn(scope);
        }

        @Override
        public void checkpoint() {
            delegate.checkpoint();
        }

        @Override
        public void flush() {
            delegate.flush();
        }

        @Override
        public void load() {
            delegate.load();
        }

        @Override
        public void clear() {
            keys().forEach(this::delete);
        }
    }
}

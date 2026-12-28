package io.floci.aws.core.storage;

import tools.jackson.core.type.TypeReference;

import java.util.Map;

/**
 * Hunt stub of floci's storage factory: only the method WaitConditionSignals' injected constructor calls.
 * The tests build WaitConditionSignals with its public no-argument constructor, which uses
 * AccountAwareStorageBackend.inMemory instead.
 */
public class StorageFactory {
    public <V> AccountAwareStorageBackend<V> create(String serviceName, String fileName,
                                                    TypeReference<Map<String, V>> typeReference) {
        throw new UnsupportedOperationException("hunt stub");
    }
}

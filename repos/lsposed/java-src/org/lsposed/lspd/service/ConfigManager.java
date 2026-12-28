package org.lsposed.lspd.service;

import org.lsposed.lspd.models.Application;
import org.lsposed.lspd.models.Module;

import java.io.Serializable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Test fake of the daemon's ConfigManager (daemon/src/main/java/org/lsposed/lspd/service/ConfigManager.java at
 * df74d83e), reduced to the in-memory module-preference cache that LSPInjectedModuleService reads.
 * updateModulePrefs (lines 475-505) and getModulePrefs (lines 515-518) keep the upstream logic: a ConcurrentHashMap per
 * (module, user) from cachedConfig.computeIfAbsent, and config.compute(group, ...) that installs a fresh HashMap
 * copy of the group. Left out: SQLite (fetchModuleConfig returns an empty map, the inserts/deletes and the
 * transaction are gone) and the useless size check. deleteModulePrefs keeps its in-memory part (lines 509-512).
 * The other members LSPModuleService calls are compile-only. The real getInstance() is a lazily created singleton;
 * resetForTest() gives every test instance its own manager.
 */
public class ConfigManager {
    private static ConfigManager instance = null;

    // packageName:userId -> group -> key -> value (upstream keys it by android.util.Pair<String, Integer>)
    private final Map<String, Map<String, HashMap<String, Object>>> cachedConfig = new ConcurrentHashMap<>();

    static ConfigManager getInstance() {
        return instance;
    }

    public static void resetForTest() {
        instance = new ConfigManager();
    }

    private Map<String, HashMap<String, Object>> fetchModuleConfig(String key) {
        return new ConcurrentHashMap<>();
    }

    public void updateModulePrefs(String moduleName, int userId, String group, Map<String, Object> values) {
        var config = cachedConfig.computeIfAbsent(moduleName + ":" + userId, this::fetchModuleConfig);
        config.compute(group, (g, prefs) -> {
            HashMap<String, Object> newPrefs = prefs == null ? new HashMap<>() : new HashMap<>(prefs);
            for (var entry : values.entrySet()) {
                var key = entry.getKey();
                var value = entry.getValue();
                if (value instanceof Serializable) {
                    newPrefs.put(key, value);
                } else {
                    newPrefs.remove(key);
                }
            }
            return newPrefs;
        });
    }

    public HashMap<String, Object> getModulePrefs(String moduleName, int userId, String group) {
        var config = cachedConfig.computeIfAbsent(moduleName + ":" + userId, this::fetchModuleConfig);
        return config.getOrDefault(group, new HashMap<>());
    }

    public void deleteModulePrefs(String moduleName, int userId, String group) {
        var config = cachedConfig.getOrDefault(moduleName + ":" + userId, null);
        if (config != null) {
            config.remove(group);
        }
    }

    public Module getModule(int uid) {
        throw new UnsupportedOperationException("ConfigManager fake");
    }

    public List<Application> getModuleScope(String packageName) {
        throw new UnsupportedOperationException("ConfigManager fake");
    }

    public boolean scopeRequestBlocked(String packageName) {
        throw new UnsupportedOperationException("ConfigManager fake");
    }

    public boolean removeModuleScope(String packageName, String scopePackageName, int userId) {
        throw new UnsupportedOperationException("ConfigManager fake");
    }
}

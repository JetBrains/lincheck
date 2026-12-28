package android.os;

import java.io.Serializable;
import java.util.HashMap;

/**
 * Stub of android.os.Bundle: a map with the members the tested LSPosed classes use. A Bundle that crosses a
 * binder call is a parcelled copy on Android; the fakes in tests/ copy the maps they put into a Bundle themselves.
 */
public final class Bundle {
    private final HashMap<String, Object> map = new HashMap<>();

    public Bundle() {
    }

    public boolean containsKey(String key) {
        return map.containsKey(key);
    }

    public void putSerializable(String key, Serializable value) {
        map.put(key, value);
    }

    public Serializable getSerializable(String key) {
        return (Serializable) map.get(key);
    }

    public void putBinder(String key, IBinder value) {
        map.put(key, value);
    }

    public int size() {
        return map.size();
    }
}

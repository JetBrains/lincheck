package android.content;

import java.util.HashMap;

/**
 * STUB of android.content.Intent: the constructor and the extras DownloadManager.enqueue uses.
 * The fake ContextCompat records started intents; the tests read the download id back with getIntExtra,
 * as DownloadService.onStartCommand does (DownloadService.kt:91).
 */
public class Intent {
    private final Class<?> component;
    private String action;
    private final HashMap<String, Object> extras = new HashMap<>();

    public Intent(Context packageContext, Class<?> cls) {
        this.component = cls;
    }

    public String getAction() {
        return action;
    }

    // The real setter returns this Intent; void keeps it usable as a Kotlin property here.
    public void setAction(String action) {
        this.action = action;
    }

    public Intent putExtra(String name, int value) {
        extras.put(name, value);
        return this;
    }

    public Intent putExtra(String name, long value) {
        extras.put(name, value);
        return this;
    }

    public Intent putExtra(String name, String value) {
        extras.put(name, value);
        return this;
    }

    public int getIntExtra(String name, int defaultValue) {
        Object v = extras.get(name);
        return v instanceof Integer ? (Integer) v : defaultValue;
    }

    public Class<?> getComponentClass() {
        return component;
    }
}

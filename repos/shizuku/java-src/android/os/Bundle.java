package android.os;

import java.util.HashMap;

/** Stub of android.os.Bundle: a map with the typed getters and setters the Shizuku code uses. */
public final class Bundle implements Parcelable {
    public static final Parcelable.Creator<Bundle> CREATOR = new Parcelable.Creator<Bundle>() {
        @Override
        public Bundle createFromParcel(Parcel source) {
            throw new UnsupportedOperationException("android.os.Bundle stub");
        }

        @Override
        public Bundle[] newArray(int size) {
            return new Bundle[size];
        }
    };

    private final HashMap<String, Object> map = new HashMap<>();

    public Bundle() {
    }

    public boolean containsKey(String key) {
        return map.containsKey(key);
    }

    public void putInt(String key, int value) {
        map.put(key, value);
    }

    public int getInt(String key) {
        return getInt(key, 0);
    }

    public int getInt(String key, int defaultValue) {
        Object o = map.get(key);
        return o instanceof Integer ? (Integer) o : defaultValue;
    }

    public void putBoolean(String key, boolean value) {
        map.put(key, value);
    }

    public boolean getBoolean(String key) {
        return getBoolean(key, false);
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        Object o = map.get(key);
        return o instanceof Boolean ? (Boolean) o : defaultValue;
    }

    public void putString(String key, String value) {
        map.put(key, value);
    }

    public String getString(String key) {
        Object o = map.get(key);
        return o instanceof String ? (String) o : null;
    }

    public void putParcelable(String key, Parcelable value) {
        map.put(key, value);
    }

    @SuppressWarnings("unchecked")
    public <T extends Parcelable> T getParcelable(String key) {
        return (T) map.get(key);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        throw new UnsupportedOperationException("android.os.Bundle stub");
    }
}

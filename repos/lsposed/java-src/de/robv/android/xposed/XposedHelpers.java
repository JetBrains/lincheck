package de.robv.android.xposed;

/** Stub of core's XposedHelpers: the three reflection helpers XposedBridge.initXResources calls (compile-only). */
public final class XposedHelpers {
    public static Object newInstance(Class<?> clazz, Object... args) {
        throw new UnsupportedOperationException("XposedHelpers stub");
    }

    public static void setStaticObjectField(Class<?> clazz, String fieldName, Object value) {
        throw new UnsupportedOperationException("XposedHelpers stub");
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        throw new UnsupportedOperationException("XposedHelpers stub");
    }
}

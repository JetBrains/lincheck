package android.content.res;

/** Stub of android.content.res.Resources: compile-only (XposedBridge.initXResources is not tested). */
public class Resources {
    public static class NotFoundException extends RuntimeException {
    }

    public static Resources getSystem() {
        throw new UnsupportedOperationException("android.content.res.Resources stub");
    }

    public int getIdentifier(String name, String defType, String defPackage) {
        throw new UnsupportedOperationException("android.content.res.Resources stub");
    }

    public TypedArray obtainTypedArray(int id) {
        throw new UnsupportedOperationException("android.content.res.Resources stub");
    }
}

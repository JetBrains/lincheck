// STUB, not upstream: the part of the Android/libsu API that RootUtils.kt compiles against; no behaviour.
package android.content;

public final class ComponentName {
    private final String pkg;
    private final String cls;
    public ComponentName(String pkg, String cls) { this.pkg = pkg; this.cls = cls; }
    public String getPackageName() { return pkg; }
    public String getClassName() { return cls; }
}

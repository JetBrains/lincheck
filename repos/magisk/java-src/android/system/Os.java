// STUB, not upstream: the part of the Android/libsu API that RootUtils.kt compiles against; no behaviour.
package android.system;

public final class Os {
    private Os() {}
    public static StructStat stat(String path) { return new StructStat(0); }
}

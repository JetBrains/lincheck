// STUB, not upstream: libsu 6.0.0 ShellUtils.onMainThread() is "Looper.myLooper() == Looper.getMainLooper()";
// no thread of a JVM test is Android's main (looper) thread, so it is false, as on every worker thread.
package com.topjohnwu.superuser;

public final class ShellUtils {
    private ShellUtils() {}
    public static boolean onMainThread() { return false; }
}

package org.lsposed.lspd.nativebridge;

import java.lang.reflect.Executable;

/** Stub of core's native HookBridge: compile-only (hooking is native and not tested). */
public class HookBridge {
    public static boolean hookMethod(boolean useModernApi, Executable hookMethod, Class<?> hooker, int priority, Object callback) {
        throw new UnsupportedOperationException("HookBridge stub");
    }

    public static boolean unhookMethod(boolean useModernApi, Executable hookMethod, Object callback) {
        throw new UnsupportedOperationException("HookBridge stub");
    }

    public static boolean deoptimizeMethod(Executable method) {
        throw new UnsupportedOperationException("HookBridge stub");
    }

    public static Object invokeOriginalMethod(Executable method, Object thisObject, Object[] args) throws Throwable {
        throw new UnsupportedOperationException("HookBridge stub");
    }
}

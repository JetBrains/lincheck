package org.lsposed.lspd.service;

import io.github.libxposed.service.IXposedScopeCallback;

/** Stub of the daemon's LSPNotificationManager: compile-only (scope requests are not tested). */
public class LSPNotificationManager {
    static void requestModuleScope(String modulePackageName, int moduleUserId, String scopePackageName, IXposedScopeCallback callback) {
        throw new UnsupportedOperationException("LSPNotificationManager stub");
    }
}

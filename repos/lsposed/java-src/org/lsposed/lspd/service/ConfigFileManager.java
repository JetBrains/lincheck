package org.lsposed.lspd.service;

import android.os.RemoteException;

import java.io.IOException;
import java.nio.file.Path;

/** Stub of the daemon's ConfigFileManager: compile-only (remote files are not tested). */
public class ConfigFileManager {
    static void ensureModuleFilePath(String path) throws RemoteException {
        throw new UnsupportedOperationException("ConfigFileManager stub");
    }

    static Path resolveModuleDir(String packageName, String dir, int userId, int uid) throws IOException {
        throw new UnsupportedOperationException("ConfigFileManager stub");
    }
}

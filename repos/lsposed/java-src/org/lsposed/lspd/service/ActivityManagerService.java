package org.lsposed.lspd.service;

import android.content.IContentProvider;
import android.os.RemoteException;

/** Stub of the daemon's ActivityManagerService: compile-only (sendBinder is not tested). */
public class ActivityManagerService {
    public static IContentProvider getContentProvider(String auth, int userId) throws RemoteException {
        throw new UnsupportedOperationException("ActivityManagerService stub");
    }
}

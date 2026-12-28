package org.lsposed.lspd.service;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

/**
 * Stub of the AIDL-generated interface of services/daemon-service/src/main/aidl/org/lsposed/lspd/service/
 * ILSPInjectedModuleService.aidl. The Stub is a local binder: a call runs in the calling thread.
 */
public interface ILSPInjectedModuleService extends IInterface {
    int getFrameworkPrivilege() throws RemoteException;

    Bundle requestRemotePreferences(String group, IRemotePreferenceCallback callback) throws RemoteException;

    ParcelFileDescriptor openRemoteFile(String path) throws RemoteException;

    String[] getRemoteFileList() throws RemoteException;

    abstract class Stub extends Binder implements ILSPInjectedModuleService {
        public Stub() {
        }

        @Override
        public IBinder asBinder() {
            return this;
        }
    }
}

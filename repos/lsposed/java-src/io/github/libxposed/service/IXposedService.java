package io.github.libxposed.service;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.util.List;

/**
 * Stub of libxposed's AIDL interface IXposedService (API 100): the methods and constants LSPModuleService uses.
 * The Stub is a local binder: a call runs in the calling thread.
 */
public interface IXposedService extends IInterface {
    int API = 100;
    int FRAMEWORK_PRIVILEGE_ROOT = 0;
    String AUTHORITY_SUFFIX = ".XposedService";
    String SEND_BINDER = "SendBinder";

    int getAPIVersion() throws RemoteException;

    String getFrameworkName() throws RemoteException;

    String getFrameworkVersion() throws RemoteException;

    long getFrameworkVersionCode() throws RemoteException;

    int getFrameworkPrivilege() throws RemoteException;

    List<String> getScope() throws RemoteException;

    void requestScope(String packageName, IXposedScopeCallback callback) throws RemoteException;

    String removeScope(String packageName) throws RemoteException;

    Bundle requestRemotePreferences(String group) throws RemoteException;

    void updateRemotePreferences(String group, Bundle diff) throws RemoteException;

    void deleteRemotePreferences(String group) throws RemoteException;

    String[] listRemoteFiles() throws RemoteException;

    ParcelFileDescriptor openRemoteFile(String path) throws RemoteException;

    boolean deleteRemoteFile(String path) throws RemoteException;

    abstract class Stub extends Binder implements IXposedService {
        public Stub() {
        }

        @Override
        public IBinder asBinder() {
            return this;
        }
    }
}

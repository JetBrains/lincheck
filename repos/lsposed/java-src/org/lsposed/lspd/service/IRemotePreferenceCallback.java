package org.lsposed.lspd.service;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

/**
 * Stub of the AIDL-generated interface of services/daemon-service/src/main/aidl/org/lsposed/lspd/service/
 * IRemotePreferenceCallback.aidl ({@code oneway void onUpdate(in Bundle map)}). The Stub is a local binder: a call
 * runs in the calling thread, which plays the hooked process's binder thread that runs the oneway transaction.
 */
public interface IRemotePreferenceCallback extends IInterface {
    void onUpdate(Bundle map) throws RemoteException;

    abstract class Stub extends Binder implements IRemotePreferenceCallback {
        public Stub() {
        }

        @Override
        public IBinder asBinder() {
            return this;
        }
    }
}

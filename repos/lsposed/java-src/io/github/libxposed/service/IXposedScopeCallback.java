package io.github.libxposed.service;

import android.os.IInterface;
import android.os.RemoteException;

/** Stub of libxposed's AIDL interface IXposedScopeCallback: compile-only (scope requests are not tested). */
public interface IXposedScopeCallback extends IInterface {
    void onScopeRequestPrompted(String packageName) throws RemoteException;

    void onScopeRequestDenied(String packageName) throws RemoteException;
}

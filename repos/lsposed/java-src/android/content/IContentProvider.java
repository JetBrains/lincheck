package android.content;

import android.os.Bundle;
import android.os.RemoteException;

/** Stub of the hidden android.content.IContentProvider: the call() overloads LSPModuleService uses (compile-only). */
public interface IContentProvider {
    Bundle call(AttributionSource attributionSource, String authority, String method, String arg, Bundle extras) throws RemoteException;

    Bundle call(String callingPkg, String featureId, String authority, String method, String arg, Bundle extras) throws RemoteException;

    Bundle call(String callingPkg, String authority, String method, String arg, Bundle extras) throws RemoteException;

    Bundle call(String callingPkg, String method, String arg, Bundle extras) throws RemoteException;
}

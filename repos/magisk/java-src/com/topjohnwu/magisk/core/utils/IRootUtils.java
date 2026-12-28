// STUB, not upstream: the Java interface AIDL generates from app/core/src/main/aidl/.../IRootUtils.aidl.
// asInterface() returns the binder itself when it is a local IRootUtils, as the generated code does
// (queryLocalInterface); the tests only pass local binders.
package com.topjohnwu.magisk.core.utils;

import android.app.ActivityManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;

public interface IRootUtils extends IInterface {
    ActivityManager.RunningAppProcessInfo getAppProcess(int pid);
    IBinder getFileSystem();
    boolean addSystemlessHosts();

    abstract class Stub extends Binder implements IRootUtils {
        public Stub() {}
        public static IRootUtils asInterface(IBinder obj) {
            return obj instanceof IRootUtils ? (IRootUtils) obj : null;
        }
        @Override public IBinder asBinder() { return this; }
    }
}

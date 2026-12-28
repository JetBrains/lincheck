// STUB, not upstream: libsu 6.0.0 RootService, the base class of RootUtils. bind() asks the system to bind the
// root service again, which later calls onServiceConnected; the tests call onServiceConnected themselves.
package com.topjohnwu.superuser.ipc;

import android.content.ComponentName;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

public abstract class RootService extends ContextWrapper {
    public RootService() { super(null); }
    public static void bind(Intent intent, ServiceConnection conn) {}
    public void onCreate() {}
    public abstract IBinder onBind(Intent intent);
    public ComponentName getComponentName() { return new ComponentName(getPackageName(), getClass().getName()); }
}

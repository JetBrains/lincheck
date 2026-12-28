// Compile-only stub of the Android framework class (no Android runtime in the hunt). Only the members that
// CoreRootService.kt uses; the START_* values are those of the Android SDK (android.app.Service).
package android.app;

import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

public abstract class Service extends Context {
    public static final int START_STICKY = 1;
    public static final int START_NOT_STICKY = 2;

    public void onCreate() {}
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }
    public void onDestroy() {}
    public abstract IBinder onBind(Intent intent);
    public final void stopSelf() {}
    protected void attachBaseContext(Context base) {}
}

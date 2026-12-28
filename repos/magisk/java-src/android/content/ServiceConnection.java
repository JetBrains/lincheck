// STUB, not upstream: the part of the Android/libsu API that RootUtils.kt compiles against; no behaviour.
package android.content;

import android.os.IBinder;

public interface ServiceConnection {
    void onServiceConnected(ComponentName name, IBinder service);
    void onServiceDisconnected(ComponentName name);
}

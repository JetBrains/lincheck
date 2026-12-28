package android.content;

import android.os.IBinder;

/** Stub of android.content.ServiceConnection. */
public interface ServiceConnection {
    void onServiceConnected(ComponentName name, IBinder service);

    void onServiceDisconnected(ComponentName name);
}

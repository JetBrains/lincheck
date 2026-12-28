package android.os;

/**
 * Stub of android.os.Binder: a local binder object. linkToDeath() is a no-op, as for a local binder on Android
 * (a local object never dies); getCallingUid() returns 0 (user 0).
 */
public class Binder implements IBinder {
    public Binder() {
    }

    public static int getCallingUid() {
        return 0;
    }

    @Override
    public void linkToDeath(DeathRecipient recipient, int flags) {
    }

    @Override
    public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
        return true;
    }
}

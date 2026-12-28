package android.os;

/** Stub of android.os.IBinder: only what the tested LSPosed classes call. */
public interface IBinder {
    interface DeathRecipient {
        void binderDied();
    }

    void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException;

    boolean unlinkToDeath(DeathRecipient recipient, int flags);
}

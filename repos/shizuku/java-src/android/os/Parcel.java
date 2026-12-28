package android.os;

/** Stub of android.os.Parcel: only the members the jars reference; none of them is used by the tests. */
public final class Parcel {
    private Parcel() {
    }

    public static Parcel obtain() {
        return new Parcel();
    }

    private static UnsupportedOperationException stub() {
        return new UnsupportedOperationException("android.os.Parcel stub");
    }

    public void recycle() {
    }

    public int dataSize() { throw stub(); }
    public int dataPosition() { throw stub(); }
    public int dataAvail() { throw stub(); }
    public void setDataPosition(int pos) { throw stub(); }
    public void appendFrom(Parcel parcel, int offset, int length) { throw stub(); }
    public void writeInterfaceToken(String interfaceName) { throw stub(); }
    public void enforceInterface(String interfaceName) { throw stub(); }
    public void writeStrongBinder(IBinder val) { throw stub(); }
    public IBinder readStrongBinder() { throw stub(); }
    public void writeInt(int val) { throw stub(); }
    public int readInt() { throw stub(); }
    public void writeLong(long val) { throw stub(); }
    public long readLong() { throw stub(); }
    public void writeString(String val) { throw stub(); }
    public String readString() { throw stub(); }
    public void writeStringArray(String[] val) { throw stub(); }
    public String[] createStringArray() { throw stub(); }
    public void writeNoException() { throw stub(); }
    public void readException() { throw stub(); }
    public void writeException(Exception e) { throw stub(); }
    public void writeTypedObject(Parcelable val, int flags) { throw stub(); }
    public <T> T readTypedObject(Parcelable.Creator<T> c) { throw stub(); }
}

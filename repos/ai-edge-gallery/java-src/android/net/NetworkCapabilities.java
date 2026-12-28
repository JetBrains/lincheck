// Compile-only stub of android.net.NetworkCapabilities (DownloadNetworkMonitor.kt). Not executed by the tests.
// Constant values as in AOSP frameworks/base core/java/android/net/NetworkCapabilities.java.
package android.net;

public final class NetworkCapabilities {
    public static final int TRANSPORT_CELLULAR = 0;
    public static final int TRANSPORT_WIFI = 1;
    public static final int TRANSPORT_BLUETOOTH = 2;
    public static final int TRANSPORT_ETHERNET = 3;
    public static final int TRANSPORT_VPN = 4;
    public static final int TRANSPORT_WIFI_AWARE = 5;
    public static final int TRANSPORT_LOWPAN = 6;
    public static final int TRANSPORT_USB = 8;
    public static final int NET_CAPABILITY_NOT_METERED = 11;

    public boolean hasTransport(int transportType) { throw new UnsupportedOperationException("stub"); }
    public boolean hasCapability(int capability) { throw new UnsupportedOperationException("stub"); }
}

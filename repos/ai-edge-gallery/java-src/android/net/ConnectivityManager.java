// Compile-only stub of android.net.ConnectivityManager (DefaultNetworkMonitor in DownloadNetworkMonitor.kt).
// Not executed by the tests.
package android.net;

public class ConnectivityManager {
    public static class NetworkCallback {
        public void onAvailable(Network network) {}
        public void onLost(Network network) {}
        public void onCapabilitiesChanged(Network network, NetworkCapabilities networkCapabilities) {}
    }

    public void registerDefaultNetworkCallback(NetworkCallback networkCallback) {
        throw new UnsupportedOperationException("stub");
    }
}

// Hunt stub: the only Context member PackageCache uses is getPackageManager().
package android.content;

import android.content.pm.PackageManager;

public class Context {
    private final PackageManager packageManager;

    public Context(PackageManager packageManager) {
        this.packageManager = packageManager;
    }

    public PackageManager getPackageManager() {
        return packageManager;
    }
}

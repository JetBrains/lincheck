// Hunt fake: a PackageManager with a fixed set of three installed apps.
// Like the real one, every call returns new lists of new objects; the flag values are AOSP's.
package android.content.pm;

import java.util.ArrayList;
import java.util.List;

public class PackageManager {
    public static final int GET_PROVIDERS = 0x00000008;
    public static final int GET_META_DATA = 0x00000080;
    public static final int GET_PERMISSIONS = 0x00001000;
    public static final int MATCH_UNINSTALLED_PACKAGES = 0x00002000;

    private static final String[] NAMES = {"android", "pkg.a", "pkg.b"};
    private static final int[] UIDS = {1000, 10002, 10003};

    public List<PackageInfo> getInstalledPackages(int flags) {
        List<PackageInfo> list = new ArrayList<>();
        for (int i = 0; i < NAMES.length; i++) {
            PackageInfo info = new PackageInfo();
            info.packageName = NAMES[i];
            info.requestedPermissions = i == 0 ? null : new String[]{"android.permission.INTERNET"};
            list.add(info);
        }
        return list;
    }

    public List<ApplicationInfo> getInstalledApplications(int flags) {
        List<ApplicationInfo> list = new ArrayList<>();
        for (int i = 0; i < NAMES.length; i++) {
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = NAMES[i];
            info.uid = UIDS[i];
            list.add(info);
        }
        return list;
    }
}

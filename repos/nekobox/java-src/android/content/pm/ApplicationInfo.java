// Hunt stub: the ApplicationInfo members PackageCache reads (loadLabel is compile-only).
package android.content.pm;

public class ApplicationInfo {
    public String packageName;
    public int uid;

    public CharSequence loadLabel(PackageManager pm) {
        return packageName;
    }
}

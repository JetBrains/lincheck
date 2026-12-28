// STUB, not upstream: the part of the Android/libsu API that RootUtils.kt compiles against; no behaviour.
package android.app;

import java.util.Collections;
import java.util.List;

public class ActivityManager {
    public static class RunningAppProcessInfo {
        public int pid;
        public RunningAppProcessInfo() {}
    }
    public List<RunningAppProcessInfo> getRunningAppProcesses() { return Collections.emptyList(); }
}

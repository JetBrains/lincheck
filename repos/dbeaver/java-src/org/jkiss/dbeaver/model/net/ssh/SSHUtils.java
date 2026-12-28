/*
 * HUNT STUB, not upstream code. Only the flag AbstractSessionController reads, with the upstream initializer
 * (SSHUtils.java:59). The rest of SSHUtils loads keys and Eclipse preferences.
 */
package org.jkiss.dbeaver.model.net.ssh;

public class SSHUtils {
    public static final boolean DISABLE_SESSION_SHARING = Boolean.getBoolean("dbeaver.ssh.disableSessionSharing");
}

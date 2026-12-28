/*
 * HUNT STUB, not upstream code. Only RuntimeUtils.isWindows(), called by
 * AbstractSessionController.createAgentIdentityRepository (not exercised by the tests).
 */
package org.jkiss.dbeaver.utils;

public final class RuntimeUtils {
    private RuntimeUtils() {
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().startsWith("windows");
    }
}

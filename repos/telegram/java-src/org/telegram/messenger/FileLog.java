// STUB (bug hunt): not upstream code. Telegram's logger: the overloads the tested classes call; they only log.
package org.telegram.messenger;

public class FileLog {
    public static void e(final Throwable e) {
        e.printStackTrace();
    }

    public static void e(final Throwable e, boolean logToAppCenter) {
        e.printStackTrace();
    }
}

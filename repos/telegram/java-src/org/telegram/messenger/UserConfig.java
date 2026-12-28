// STUB (bug hunt): not upstream code. Compile-time stand-in for a Telegram class that the tested code
// references but whose behaviour the tests never use: every method throws.
// MAX_ACCOUNT_COUNT has the upstream value (UserConfig.java:29).
package org.telegram.messenger;

public class UserConfig {
    public final static int MAX_ACCOUNT_COUNT = 4;

    public static UserConfig getInstance(int num) {
        throw new UnsupportedOperationException("stub");
    }
}

// STUB (bug hunt): not upstream code. Compile-time stand-in for a Telegram class that the tested code
// references but whose behaviour the tests never use: every method throws.
package org.telegram.messenger;

public class MemberRequestsController {
    public static MemberRequestsController getInstance(int num) {
        throw new UnsupportedOperationException("stub");
    }
}

// STUB (bug hunt): not upstream code. Compile-time stand-in for a Telegram class that the tested code
// references but whose behaviour the tests never use: every method throws.
package org.telegram.messenger;

public class ContactsController {
    public static ContactsController getInstance(int num) {
        throw new UnsupportedOperationException("stub");
    }
}

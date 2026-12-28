// STUB (not upstream): the part of android.app.Service that Installer.kt calls. Tests override stopSelf to count calls.
package android.app

import android.content.Context

abstract class Service : Context() {
    open fun stopSelf() {}
}

// Compile-only stubs, see AppStubs.kt.
package com.v2ray.ang.handler

import android.content.Context

object NotificationManager {
    fun ensureForeground() {}
}

object AppLocaleManager {
    fun localizedContext(context: Context): Context = context
}

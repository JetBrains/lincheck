// STUB, not upstream. Upstream Info (app/core/.../core/Info.kt) is an object whose initialiser reads
// android.os.Build and system properties; RootUtils only reads its plain flag `isRooted` (Info.kt:32).
package com.topjohnwu.magisk.core

object Info {
    var isRooted = false
}

// STUB, not upstream. Upstream Const (app/core/.../core/Const.kt) reads android.os.Build and Process in its
// initialiser; RootUtils only uses the constant MODULE_PATH (Const.kt:17), copied here.
package com.topjohnwu.magisk.core

object Const {
    const val MODULE_PATH = "/data/adb/modules"
}

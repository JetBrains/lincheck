// Compile-only stub, see AppStubs.kt (the real LogUtil reads MMKV and calls android.util.Log).
package com.v2ray.ang.util

object LogUtil {
    fun d(tag: String, message: String) {}
    fun i(tag: String, message: String) {}
    fun w(tag: String, message: String) {}
    fun e(tag: String, message: String) {}
    fun e(tag: String, message: String, throwable: Throwable) {}
}

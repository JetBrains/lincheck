// STUB (not upstream): same signature as core/common/.../LogcatExtensions.kt, but logs nothing.
package tachiyomi.core.common.util.system

import logcat.LogPriority

@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
inline fun Any.logcat(
    priority: LogPriority = LogPriority.DEBUG,
    throwable: Throwable? = null,
    message: () -> String = { "" },
) {}

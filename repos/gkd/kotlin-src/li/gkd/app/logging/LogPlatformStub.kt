// STUB, not an upstream file. FileLogWriter.kt needs two declarations of the multiplatform logging API:
//  - enum LogLevel, copied verbatim from gkd-app/src/commonMain/kotlin/li/gkd/app/logging/LogPlatform.kt:5-10;
//  - writePlatformLog, the JVM `actual` of gkd-app/src/jvmMain/kotlin/li/gkd/app/logging/LogPlatform.jvm.kt:16-18,
//    body copied verbatim, without the `expect`/`actual` keywords (the kit compiles plain JVM Kotlin).
// formatLogValue and logMetadata of the same files are not used by FileLogWriter and are left out.
package li.gkd.app.logging

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

fun writePlatformLog(level: LogLevel, tag: String, message: String) {
    System.err.println("${level.name} $tag: $message")
}

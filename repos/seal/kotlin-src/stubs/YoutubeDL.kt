// Stubs for youtubedl-android 0.17.3 (io.github.junkfood02.youtubedl-android:library, an Android AAR that runs a
// bundled Python + yt-dlp). Signatures as in its sources jar
// (https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android/library/0.17.3/library-0.17.3-sources.jar).
package com.yausername.youtubedl_android

object YoutubeDL {
    /**
     * Upstream (YoutubeDL.kt:125-142) destroys the yt-dlp process registered under [id] and returns true when that
     * process was alive. The tests only call it for a task in the Running state, i.e. with a live process,
     * so the fake answers true: "the process was found and killed".
     */
    fun destroyProcessById(id: String): Boolean = true

    class CanceledException : Exception()
}

class YoutubeDLResponse(
    val command: List<String?>,
    val exitCode: Int,
    val elapsedTime: Long,
    val out: String,
    val err: String
)

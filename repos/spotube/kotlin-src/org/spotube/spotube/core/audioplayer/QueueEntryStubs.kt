// HUNT STUB, compile-only: not an upstream file.
// TrackAnalysis.kt (copied unmodified) names MediaItem and QueueEntry in helper functions
// (analysisKey, albumKey, entriesByMediaUrl) that TrackAnalysisRepository never calls and the tests never run.
// The real types (AudioPlayerModels.kt) pull in the plugin_interfaces models; these stubs keep only the members
// those helpers read.
package org.spotube.spotube.core.audioplayer

data class MediaItem(val title: String, val url: String)

data class StubAlbum(val id: String)

data class StubTrack(val id: String, val title: String, val album: StubAlbum?)

sealed interface QueueEntry {
    val url: String

    data class StreamingTrack(val track: StubTrack, override val url: String) : QueueEntry

    data class LocalTrack(override val url: String, val name: String, val album: String?) : QueueEntry
}

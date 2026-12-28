// SmartTube @d0f199ee — vendored ExoPlayer (exoplayer-amzn-2.10.6) com.google.android.exoplayer2.util.TimestampAdjuster:
// the initialization handoff of the HLS timestamp adjuster between the chunk that is the master timestamp source and the
// chunks of the other renditions, each loaded on its own Loader thread.
// HlsMediaChunk.loadMedia (hls/.../HlsMediaChunk.java:318-325): a non-master chunk calls waitUntilInitialized(); the master sets
// the first sample timestamp if it is still DO_NOT_OFFSET, then its extractor adjusts the samples.
// TimestampAdjuster.java:41: "Volatile to allow isInitialized to be called on a different thread to adjustSampleTimestamp."
// The offset (timestampOffsetUs, line 39) is a plain field: it is written by the master before the volatile/monitor write of
// lastSampleTimestampUs (lines 142-150) and read by the other threads after they saw that write (lines 152, 93).
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.util.TimestampAdjuster
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

private const val START_US = 1_000_000L

/**
 * A fresh adjuster as TimestampAdjusterProvider.getAdjuster creates it (DO_NOT_OFFSET). The master chunk starts at 1 s and
 * adjusts samples at 5.000 s and 5.040 s; an audio rendition's chunk waits for the initialization, reads the offset as
 * SpliceInfoSectionReader does (line 48) and adjusts an MPEG-TS timestamp of 5.020 s (adjustTsTimestamp, the TS extractor's
 * path). Expected in every execution: "1000000,1040000|-4000000,1020000".
 */
fun hlsInitialization(): String {
    val adjuster = TimestampAdjuster(TimestampAdjuster.DO_NOT_OFFSET)
    val out = LongArray(4)
    val master = thread {
        if (adjuster.firstSampleTimestampUs == TimestampAdjuster.DO_NOT_OFFSET) {
            adjuster.setFirstSampleTimestampUs(START_US)
        }
        out[0] = adjuster.adjustSampleTimestamp(5_000_000L)
        out[1] = adjuster.adjustSampleTimestamp(5_040_000L)
    }
    val audio = thread {
        adjuster.waitUntilInitialized()
        out[2] = adjuster.timestampOffsetUs
        out[3] = adjuster.adjustTsTimestamp(TimestampAdjuster.usToPts(5_020_000L))
    }
    master.join()
    audio.join()
    return StringBuilder().append(out[0]).append(',').append(out[1]).append('|')
        .append(out[2]).append(',').append(out[3]).toString()
}

private const val EXPECTED = "1000000,1040000|-4000000,1020000"

class TimestampAdjusterTest {
    private fun checkAll(model: Model) {
        check(C.TIME_UNSET == Long.MIN_VALUE + 1)
        val e = explore(model, invocations = 5_000) { hlsInitialization() }
        println("hlsInitialization: $e")
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception, see above" }
        check(e.values.isNotEmpty()) { "no execution completed" }
        check(e.distinctValues == setOf(EXPECTED)) { "unexpected outcomes ${e.distinctValues}" }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(3_000) { val o = hlsInitialization(); check(o == EXPECTED) { o } }
    }

    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}

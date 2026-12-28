// NewPipe @a3e8fdeb — org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHolder (upstream, unmodified,
// compiled from java-src/ with the stubs listed in RESULT.md).
//
// The player calls resetFrom(context, framesets) on the main thread whenever the video changes
// (VideoPlayerUi.onMetadataChanged, VideoPlayerUi.java:1083). resetFrom stores a fresh request id in the plain field
// currentUpdateRequestIdentifier (SeekbarPreviewThumbnailHolder.java:47-48) and runs resetFromAsync on a new
// single-thread executor (lines 50-60), so the tasks of two quick video switches run at the same time. The class
// promises that "if the reset is still undergoing and another reset starts, only the last reset is processed"
// (lines 40-41). Each task clears the shared frame map (lines 66-68), generates the frames of each storyboard image
// into a private map, and copies them into the shared map only "if we are still the latest request" (lines 143-147).
//
// resetFrom hard-wires Executors.newSingleThreadExecutor(), whose worker threads the test could not join, so the test
// reproduces resetFrom's two steps itself: the same plain store of the request id (through a VarHandle on the private
// field) and the same task, the private resetFromAsync (through a MethodHandle), on a thread started after the store,
// as the executor's submit is. Everything the tasks and the reader run is the upstream code.
//
// Property: after resetFrom(A), resetFrom(B) and the end of both tasks, the seekbar preview shows only frames of
// video B. Each video has one storyboard image with one frame at position 0, and the fake image loader returns a
// Bitmap that remembers its URL, so getBitmapAt(0) tells which video's frame the preview would show.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHolder
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.lang.invoke.VarHandle
import java.util.UUID

private val LOOKUP: MethodHandles.Lookup =
    MethodHandles.privateLookupIn(SeekbarPreviewThumbnailHolder::class.java, MethodHandles.lookup())

/** The private field `currentUpdateRequestIdentifier` (line 42); resetFrom writes it with a plain store (line 48). */
private val CURRENT_REQUEST: VarHandle = LOOKUP.findVarHandle(
    SeekbarPreviewThumbnailHolder::class.java, "currentUpdateRequestIdentifier", UUID::class.java
)

/** The private method `resetFromAsync(int, List<Frameset>, UUID)` (lines 63-91) that resetFrom's executor runs. */
private val RESET_FROM_ASYNC: MethodHandle = LOOKUP.findVirtual(
    SeekbarPreviewThumbnailHolder::class.java, "resetFromAsync",
    MethodType.methodType(Void.TYPE, Int::class.javaPrimitiveType!!, List::class.java, UUID::class.java)
)

/** SeekbarPreviewThumbnailHelper.SeekbarPreviewThumbnailType.HIGH_QUALITY, the default setting. */
private const val HIGH_QUALITY = 0

/**
 * SeekbarPreviewThumbnailHolder.resetFrom (lines 44-61) with its executor replaced by a thread:
 * the plain store of the request id (line 48), then the task of line 53 on a thread that the store happens-before.
 */
private fun resetFrom(holder: SeekbarPreviewThumbnailHolder, video: List<Frameset>, request: UUID): Thread {
    CURRENT_REQUEST.set(holder, request)
    val worker = Thread { RESET_FROM_ASYNC.invoke(holder, HIGH_QUALITY, video, request) }
    worker.start()
    return worker
}

/** One storyboard image with one 10x10 frame at position 0 (Frameset: urls, width, height, count, ms per frame, x, y). */
private fun video(url: String): List<Frameset> = java.util.List.of(Frameset(java.util.List.of(url), 10, 10, 1, 1000, 1, 1))

/**
 * The player switches from video A to video B. Returns the URL of the frame the seekbar preview shows at position 0
 * once both tasks have finished: "b" is expected, "a" is a frame of the previous video, "none" means no frame.
 *
 * @param finishAFirst control: B is requested only after A's task has finished; then "b" is the only outcome.
 */
fun twoResets(finishAFirst: Boolean): String {
    val holder = SeekbarPreviewThumbnailHolder()
    val workerA = resetFrom(holder, video("a"), UUID(0L, 1L))
    if (finishAFirst) workerA.join()
    val workerB = resetFrom(holder, video("b"), UUID(0L, 2L))
    workerA.join()
    workerB.join()
    return holder.getBitmapAt(0).orElse(null)?.toString() ?: "none"
}

private const val EXPECTED = "b"

class FindingSeekbarPreviewResetTest {
    init {
        // Loads and links everything once outside the checkers (classes, lambdas, string concatenation, SecureRandom).
        check(twoResets(true) == EXPECTED)
    }

    private fun checkModel(model: Model) {
        val control = explore(model, invocations = 20_000) { twoResets(finishAFirst = true) }
        println("control (B requested after A's task finished): $control")
        val e = explore(model, invocations = 20_000) { twoResets(finishAFirst = false) }
        println("overlapping resets: $e")
        check(control.exhausted && control.failure == null && control.exceptions.isEmpty() &&
            control.distinctValues == setOf(EXPECTED)) { "control: unexpected result, see above" }
        check(e.failure == null && e.exceptions.isEmpty()) { "overlapping resets: failure or exception, see above" }
        check(e.distinctValues == setOf(EXPECTED)) {
            "overlapping resets: after the switch to video B the seekbar preview shows ${e.distinctValues - EXPECTED}"
        }
    }

    /**
     * The classic checker stops at the first failing interleaving, so each wrong outcome gets its own search
     * (and its own trace in the log): "a", a frame of the previous video, and "none", no frame at all.
     */
    @Test fun classic() {
        Lincheck.runConcurrentTest(2_000) {
            val o = twoResets(finishAFirst = true)
            check(o == EXPECTED) { "control: $o" }
        }
        val found = mutableListOf<String>()
        for (wrong in listOf("a", "none")) {
            try {
                Lincheck.runConcurrentTest(10_000) {
                    val o = twoResets(finishAFirst = false)
                    check(o != wrong) { "overlapping resets: after the switch to video B the seekbar preview shows '$o'" }
                }
                println("outcome '$wrong': not found in 10000 invocations")
            } catch (e: LincheckAssertionError) {
                println("outcome '$wrong' found:\n$e")
                found += wrong
            }
        }
        check(found.isEmpty()) { "overlapping resets: after the switch to video B the seekbar preview shows $found" }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}

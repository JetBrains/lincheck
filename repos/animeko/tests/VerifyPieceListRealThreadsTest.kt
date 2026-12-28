// Verifier of animeko (run 3): F1 and F3 on real threads, without Lincheck. The test FAILS when a bad outcome is seen.
//
// F1. Thread A is the libtorrent event thread: onPieceFinishedImpl writes `state = FINISHED` through the torrent's
// DefaultPieceList (AnitorrentDownloadSession.kt:465). Thread B is the player's reading thread: it runs
// TorrentInput.fillBuffer's check-then-wait (TorrentInput.kt:137-146) on the file's slice of that list
// (TorrentFilePieceMatcher slices it, AnitorrentDownloadSession.kt:374-378), with runBlocking on a context that
// carries a session job, as mpv/VLC pass one (an `awaitJob`). onWait is a no-op here; in the app it is
// updatePieceDeadlinesForSeek, which only widens the window. A reader still blocked 300 ms after the finish, with the
// piece FINISHED, has lost its wakeup; the test then cancels the job, as closing the player does, to free it.
//
// F3. Thread A runs onPieceDownloading's compareAndSetState(READY, DOWNLOADING) (AnitorrentDownloadSession.kt:445-448),
// thread B the finish. `cas=true state=DOWNLOADING` is the overwrite.
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import me.him188.ani.app.torrent.api.pieces.MutablePieceList
import me.him188.ani.app.torrent.api.pieces.PieceList
import me.him188.ani.app.torrent.api.pieces.PieceState
import me.him188.ani.app.torrent.api.pieces.slice
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

class VerifyPieceListRealThreadsTest {
    private fun finish(all: MutablePieceList) {
        with(all) { getByPieceIndex(0).state = PieceState.FINISHED }
    }

    private fun casDownloading(all: MutablePieceList): Boolean =
        with(all) { getByPieceIndex(0).compareAndSetState(PieceState.READY, PieceState.DOWNLOADING) }

    private fun stateOf(list: PieceList): PieceState = with(list) { getByPieceIndex(0).state }

    /** TorrentInput.fillBuffer, lines 137-146, with onWait = {}. */
    private fun fillBufferWait(pieces: PieceList, awaitCoroutineContext: CoroutineContext): String {
        val piece = pieces.getByPieceIndex(0)
        with(pieces) {
            if (piece.state != PieceState.FINISHED) {
                return try {
                    runBlocking(awaitCoroutineContext) {
                        piece.awaitFinished()
                    }
                    "waited, woken"
                } catch (e: CancellationException) {
                    "waited, cancelled"
                }
            }
        }
        return "no wait"
    }

    @Test
    fun realThreads() {
        val rnd = Random(20261212)
        val racer = VerifyTwoThreads()

        // F1
        val f1 = sortedMapOf<String, Int>()
        var lost = 0
        var rounds1 = 0
        val t1 = System.nanoTime()
        while (rounds1 < 20_000 && lost < 5 && System.nanoTime() - t1 < 25_000_000_000L) {
            rounds1++
            val all = PieceList.create(numPieces = 1) { 16L }
            val fileSlice = all.slice(0, 1)
            val awaitJob = Job()
            val sa = rnd.nextInt(0, 600)
            val sb = rnd.nextInt(0, 600)
            var reader = "?"
            val ok = racer.race(
                a = { verifySpin(sa); finish(all) },
                b = { verifySpin(sb); reader = fillBufferWait(fileSlice, awaitJob) },
                timeoutMs = 300,
            )
            val key = if (ok) {
                "reader=$reader state=${stateOf(all)}"
            } else {
                val finisherDone = racer.aDone()
                val state = stateOf(all)
                lost++
                awaitJob.cancel()
                racer.awaitRound()
                "reader still blocked 300 ms after the round (finisher done=$finisherDone, state=$state), then $reader by cancelling its job"
            }
            f1.merge(key, 1, Int::plus)
        }
        println("F1 real threads: $rounds1 rounds in ${(System.nanoTime() - t1) / 1_000_000} ms")
        f1.forEach { (k, v) -> println("  $v x $k") }

        // F3
        val f3 = sortedMapOf<String, Int>()
        var rounds3 = 0
        val t3 = System.nanoTime()
        while (rounds3 < 400_000 && System.nanoTime() - t3 < 20_000_000_000L) {
            rounds3++
            val all = PieceList.create(numPieces = 1) { 16L }
            val sa = rnd.nextInt(0, 64)
            val sb = rnd.nextInt(0, 64)
            var cas = false
            check(racer.race(a = { verifySpin(sa); cas = casDownloading(all) }, b = { verifySpin(sb); finish(all) }, 10_000))
            f3.merge("cas=$cas state=${stateOf(all)}", 1, Int::plus)
        }
        println("F3 real threads: $rounds3 rounds in ${(System.nanoTime() - t3) / 1_000_000} ms")
        f3.forEach { (k, v) -> println("  $v x $k") }
        racer.close()

        val overwritten = f3["cas=true state=DOWNLOADING"] ?: 0
        println("VERIFY_RESULT F1 lostWakeups=$lost/$rounds1 F3 overwrites=$overwritten/$rounds3")
        check(lost == 0 && overwritten == 0) {
            "bad outcomes on real threads: F1 lost wakeups=$lost, F3 overwritten finishes=$overwritten"
        }
    }
}

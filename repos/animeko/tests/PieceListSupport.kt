// animeko @ 6e12644 — shared fixture of the DefaultPieceList tests
// (me.him188.ani.app.torrent.api.pieces.DefaultPieceList, torrent/api/src/commonMain/kotlin/api/pieces/PieceList.kt).
//
// The operations replay, line for line, what the production callers do with one piece:
// - the libtorrent event thread finishes a piece: AnitorrentDownloadSession.onPieceFinishedImpl (line 465)
//   `info.allPiecesInTorrent.getByPieceIndex(pieceIndex).state = PieceState.FINISHED`;
// - the same thread (or the deferred-task drain, lines 334-353) marks it downloading:
//   AnitorrentDownloadSession.onPieceDownloading (lines 445-448) `compareAndSetState(READY, DOWNLOADING)`;
// - the player's reading thread waits for it: TorrentInput.fillBuffer (TorrentInput.kt:139-146)
//   `if (piece.state != PieceState.FINISHED) { runBlocking(...) { onWait(piece); piece.awaitFinished() } }`.
//   The test starts the await in a coroutine without a dispatcher (startCoroutine) instead of runBlocking, so the
//   operation returns at once; a finishing thread resumes the coroutine inside notifyPieceStateChanges.
import me.him188.ani.app.torrent.api.pieces.MutablePieceList
import me.him188.ani.app.torrent.api.pieces.PieceList
import me.him188.ani.app.torrent.api.pieces.PieceState
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class PieceFixture {
    /** One piece of 16 bytes, READY, as PieceList.create builds it for a torrent (PieceList.kt:133-150). */
    val pieces: MutablePieceList = PieceList.create(numPieces = 1) { 16L }

    @Volatile private var waited = false
    @Volatile private var woken = false

    fun finish() {
        with(pieces) { getByPieceIndex(0).state = PieceState.FINISHED }
    }

    fun downloading(): Boolean =
        with(pieces) { getByPieceIndex(0).compareAndSetState(PieceState.READY, PieceState.DOWNLOADING) }

    /** TorrentInput.fillBuffer's check-then-await; `true` when the piece was already finished. */
    fun read(): Boolean {
        val list = pieces
        val piece = list.getByPieceIndex(0)
        with(list) { if (piece.state == PieceState.FINISHED) return true }
        waited = true
        val await: suspend () -> Unit = { with(list) { piece.awaitFinished() } }
        await.startCoroutine(Continuation(EmptyCoroutineContext) { woken = true })
        return false
    }

    fun state(): String = with(pieces) { getByPieceIndex(0).state.name }

    /** `still waiting` with state FINISHED is the lost wakeup: the reader waits for a piece that is already done. */
    fun outcome(): String = "state=${state()} " + when {
        !waited -> "no wait"
        woken -> "woken"
        else -> "still waiting"
    }

    companion object {
        /** Loads and initialises the classes once, outside the model checker. */
        fun warmUp() {
            PieceFixture().run { check(read() == false); finish(); check(outcome() == "state=FINISHED woken") }
            PieceFixture().run { finish(); check(read()); check(outcome() == "state=FINISHED no wait") }
            PieceFixture().run { check(downloading()); finish(); check(state() == "FINISHED") }
        }
    }
}

// animeko @ 6e12644 — DefaultPieceList.awaitFinished loses the wakeup of a piece that finishes between the reader's
// state check and its subscription: the reader then waits forever for a piece that is already FINISHED.
//
// awaitFinished (PieceList.kt:247-261) subscribes and only ever reacts to a later notification; it does not look at
// the state after subscribing. TorrentInput.fillBuffer checks the state first (TorrentInput.kt:140), so a piece
// that finishes after the check and before subscribe (PieceSubscribable.kt:58-68) notifies an empty subscription
// list (PieceSubscribable.kt:49-56) and no later notification for that piece ever comes.
//
// One READY piece. finish() (libtorrent thread) || read() (player thread); post: outcome().
// Sequential orders: finish, read -> read() = true, "state=FINISHED no wait";
//                    read, finish -> read() = false, "state=FINISHED woken".
// "state=FINISHED still waiting" (with read() = false) matches no order.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPieceListLostWakeupTest {
    private val f = PieceFixture()

    @Operation fun finish() = f.finish()
    @Operation fun read(): Boolean = f.read()
    @Operation fun outcome(): String = f.outcome()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPieceListLostWakeupTest::finish) }
                    thread { actor(FindingPieceListLostWakeupTest::read) }
                }
                post { actor(FindingPieceListLostWakeupTest::outcome) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { PieceFixture.warmUp() }
    }
}

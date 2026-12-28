// animeko @ 6e12644 — DefaultPieceList.compareAndSetState(READY, DOWNLOADING) overwrites a concurrent
// `state = FINISHED`: the piece ends DOWNLOADING although it was finished.
//
// compareAndSetState holds `lock` while it compares and stores (PieceList.kt:223-231), but the `state` setter writes
// the plain array slot without the lock (PieceList.kt:214-219). A FINISHED store that lands between the compare
// (line 225) and the store (line 226) is overwritten.
//
// One READY piece. downloading() || finish(); post: state().
// Sequential orders: downloading, finish -> true, FINISHED;  finish, downloading -> false, FINISHED.
// "true" with DOWNLOADING matches no order.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPieceListCasOverwriteTest {
    private val f = PieceFixture()

    @Operation fun downloading(): Boolean = f.downloading()
    @Operation fun finish() = f.finish()
    @Operation fun state(): String = f.state()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPieceListCasOverwriteTest::downloading) }
                    thread { actor(FindingPieceListCasOverwriteTest::finish) }
                }
                post { actor(FindingPieceListCasOverwriteTest::state) }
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

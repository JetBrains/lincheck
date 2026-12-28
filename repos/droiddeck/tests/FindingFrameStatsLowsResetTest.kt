// DroidDeck @0b822d4f — FrameStats.lows() caches the 1%-low figures of frames that a concurrent reset() discarded.
// lows() copies the ring under the monitor (GameFrames.kt:132-136), computes outside it (137-142), and stores the result
// as its cache under the monitor again (143-146) without checking that no reset() (lines 70-88, which empties the ring
// and clears the cache at 79-81) ran in between. The next lows() within 250 ms (line 133, LOWS_RECOMPUTE_NS line 158)
// returns the old figures although the ring is empty.
// Two frames (10 ms, 20 ms) are recorded; the HUD reads lows() while the frame feed resets the statistics.
// Sequentially the final lows() is "0.0/0.0/0.0" (Lows.EMPTY) in both orders.
import com.droiddeck.launcher.hud.FrameStats
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingFrameStatsLowsResetTest {
    private val stats = FrameStats()

    @Operation fun add(ms: Int) = stats.add(ms * 1_000_000L, FRAME_NOW_NS)
    @Operation fun reset() = stats.reset()
    @Operation fun lows(): String = stats.lows(FRAME_NOW_NS).render()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingFrameStatsLowsResetTest::add, 10)
                    actor(FindingFrameStatsLowsResetTest::add, 20)
                }
                parallel {
                    thread { actor(FindingFrameStatsLowsResetTest::lows) }
                    thread { actor(FindingFrameStatsLowsResetTest::reset) }
                }
                post { actor(FindingFrameStatsLowsResetTest::lows) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            FrameStats().apply { add(10_000_000L, FRAME_NOW_NS); add(20_000_000L, FRAME_NOW_NS); lows(FRAME_NOW_NS); reset() }
        }
    }
}

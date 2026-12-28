// DroidDeck @0b822d4f — com.droiddeck.launcher.hud.FrameStats
// (app/src/main/java/com/droiddeck/launcher/hud/GameFrames.kt:7-160, copied unmodified into kotlin-src/ with HudFrames.kt,
// which GameFrames.kt needs to compile; FrameStats itself never touches it).
//
// The performance HUD's frame statistics. GameFrameFeed.poll feeds it from a Choreographer frame callback on the main
// thread (reset() when the gamescope feed takes over, then add() per frame, GameFrames.kt:219-223;
// DroidDeckHudHost.kt:108-114); the compositor thread adds compositor frames (onCompositorFrame, GameFrames.kt:247-258,
// through the JNI callback WaylandCompositor.onCompositorFrame and DroidDeckHudHost.kt:103-104); the HUD view reads
// lows() on Dispatchers.IO (DroidDeckHudView.kt:407-409). add/reset are @Synchronized; lows() copies the ring under the
// lock, sorts outside it, and stores the result as a 250 ms cache under the lock again (lines 130-148).
// Random scenarios over add/reset/lows/count, with the clock passed in as a constant (the HUD passes System.nanoTime()).
import com.droiddeck.launcher.hud.FrameStats
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** The time every operation passes as "now"; frame times are in milliseconds. */
const val FRAME_NOW_NS = 10_000_000_000L

internal fun FrameStats.Lows.render(): String = "$low1Fps/$low01Fps/$low001Fps"

@Param(name = "ms", gen = IntGen::class, conf = "10:40")
class FrameStatsTest {
    private val stats = FrameStats()

    @Operation fun add(@Param(name = "ms") ms: Int) = stats.add(ms * 1_000_000L, FRAME_NOW_NS)
    @Operation fun reset() = stats.reset()
    @Operation fun lows(): String = stats.lows(FRAME_NOW_NS).render()
    @Operation fun count(): Long = stats.count

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Loads FrameStats and the Kotlin helpers lows() calls outside the checker.
            FrameStats().apply { add(10_000_000L, FRAME_NOW_NS); add(20_000_000L, FRAME_NOW_NS); lows(FRAME_NOW_NS); reset() }
        }
    }
}

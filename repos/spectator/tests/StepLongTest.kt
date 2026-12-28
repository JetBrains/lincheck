// Spectator 1.10.12 — StepLong (com.netflix.spectator.impl): a counter for the current step interval plus the value
// of the last completed interval, rolled over by whichever thread first passes an interval boundary.
// Random scenarios over increments and polls at times 0, 10 and 20 with a step of 10.
import com.netflix.spectator.api.ManualClock
import com.netflix.spectator.api.spectatorWarmup
import com.netflix.spectator.impl.StepLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "t", gen = IntGen::class, conf = "0:2")
class StepLongTest {
    // Step of 10 ms and the clock at 0: the first interval is [0, 10). `now` is passed explicitly, the clock is never moved.
    private val v = StepLong(0L, ManualClock(), 10L)

    @Operation fun inc(@Param(name = "t") t: Int): Long = v.incrementAndGet(t * 10L)
    @Operation fun poll(@Param(name = "t") t: Int): Long = v.poll(t * 10L)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { spectatorWarmup() } }
}

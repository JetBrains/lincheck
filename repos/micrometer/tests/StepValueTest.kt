// Micrometer 1.18.0 — StepValue (through StepLong), the step-interval value behind StepCounter and the
// step meters of every push registry: add() records into the current step, poll() rolls the step over at a
// step boundary and returns the value of the last completed step.
import io.micrometer.core.instrument.step.StepLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Step of 1 ms; the clock moves only through `tick()`. */
@Param(name = "v", gen = IntGen::class, conf = "2:4")
class StepValueTest {
    // Class initialisers run here, before Lincheck starts, not inside an explored execution.
    companion object { init { StepLong(ManualClock(), 1).poll() } }

    private val clock = ManualClock()
    private val value = StepLong(clock, 1)

    @Operation fun add(@Param(name = "v") v: Int) { value.current.add(v.toLong()) }
    @Operation fun poll(): Long = value.poll()
    @Operation fun tick() { clock.advance(1) }

    @Test fun classic() = Lincheck.runConcurrentTest(randomOptions(), this::class.java)
    @Test fun sc() = randomOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = randomOptions().model(Model.JMM).checkOrFail(this::class.java)
}

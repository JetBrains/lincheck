// Micrometer 1.18.0 — TimeWindowMax, the decaying maximum behind Timer.max() and DistributionSummary.max().
import io.micrometer.core.instrument.distribution.TimeWindowMax
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * A ring of two buckets that rotates every millisecond: a sample stays visible for 2 ms
 * ("complete expiry happens after this expiry * buffer length", DistributionStatisticConfig).
 * Every operation may run in any thread; the clock moves only through `tick()`.
 */
@Param(name = "v", gen = IntGen::class, conf = "2:4")
class TimeWindowMaxTest {
    // Class initialisers run here, before Lincheck starts, not inside an explored execution.
    companion object { init { TimeWindowMax(ManualClock(), 1, 2).apply { record(1.0); poll() } } }

    private val clock = ManualClock()
    private val max = TimeWindowMax(clock, 1, 2)

    @Operation fun record(@Param(name = "v") v: Int) { max.record(v.toDouble()) }
    @Operation fun poll(): Int = max.poll().toInt()
    @Operation fun tick() { clock.advance(1) }

    @Test fun classic() = Lincheck.runConcurrentTest(randomOptions(), this::class.java)
    @Test fun sc() = randomOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = randomOptions().model(Model.JMM).checkOrFail(this::class.java)
}

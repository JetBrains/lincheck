// Micrometer 1.18.0 — StepBucketHistogram, the step (delta) histogram of the OTLP and other push registries:
// recordLong() counts a sample in its bucket, takeSnapshot() returns the bucket counts of the last completed step.
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micrometer.core.instrument.distribution.StepBucketHistogram
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Creates a histogram with a step of 1 ms and the bucket boundaries 10 and 20. */
fun newStepBucketHistogram(clock: ManualClock) = StepBucketHistogram(
    clock, 1,
    DistributionStatisticConfig.builder()
        .serviceLevelObjectives(10.0, 20.0)
        .minimumExpectedValue(1.0)
        .maximumExpectedValue(100.0)
        .build(),
    false, false,
)

@Param(name = "v", gen = IntGen::class, conf = "5:15")
class StepBucketHistogramTest {
    // Class initialisers run here, before Lincheck starts, not inside an explored execution.
    companion object { init { newStepBucketHistogram(ManualClock()).takeSnapshot(0, 0.0, 0.0) } }

    private val clock = ManualClock()
    private val histogram = newStepBucketHistogram(clock)

    @Operation fun record(@Param(name = "v") v: Int) { histogram.recordLong(v.toLong()) }
    @Operation fun snapshot(): List<Int> = histogram.takeSnapshot(0, 0.0, 0.0).histogramCounts().map { it.count().toInt() }
    @Operation fun tick() { clock.advance(1) }

    @Test fun classic() = Lincheck.runConcurrentTest(randomOptions(), this::class.java)
    @Test fun sc() = randomOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = randomOptions().model(Model.JMM).checkOrFail(this::class.java)
}

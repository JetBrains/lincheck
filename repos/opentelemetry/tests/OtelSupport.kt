// OpenTelemetry Java SDK 1.68.0 (opentelemetry-sdk-metrics) — helpers shared by the storage tests.
// The tests live in the package of the storages because DeltaSynchronousMetricStorage and
// CumulativeSynchronousMetricStorage are package-private; they are built with the same factory the SDK uses,
// DefaultSynchronousMetricStorage.create (DefaultSynchronousMetricStorage.java:65-86).
package io.opentelemetry.sdk.metrics.internal.state

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.common.Clock
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.common.InstrumentationScopeInfo
import io.opentelemetry.sdk.common.export.MemoryMode
import io.opentelemetry.sdk.metrics.InstrumentType
import io.opentelemetry.sdk.metrics.InstrumentValueType
import io.opentelemetry.sdk.metrics.View
import io.opentelemetry.sdk.metrics.data.AggregationTemporality
import io.opentelemetry.sdk.metrics.data.HistogramPointData
import io.opentelemetry.sdk.metrics.data.LongPointData
import io.opentelemetry.sdk.metrics.data.MetricData
import io.opentelemetry.sdk.metrics.data.PointData
import io.opentelemetry.sdk.metrics.export.CollectionRegistration
import io.opentelemetry.sdk.metrics.export.MetricReader
import io.opentelemetry.sdk.metrics.internal.aggregator.Aggregator
import io.opentelemetry.sdk.metrics.internal.aggregator.DoubleExplicitBucketHistogramAggregator
import io.opentelemetry.sdk.metrics.internal.aggregator.EmptyMetricData
import io.opentelemetry.sdk.metrics.internal.aggregator.LongSumAggregator
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor
import io.opentelemetry.sdk.metrics.internal.descriptor.MetricDescriptor
import io.opentelemetry.sdk.metrics.internal.exemplar.ExemplarReservoirFactory
import io.opentelemetry.sdk.metrics.internal.export.RegisteredReader
import io.opentelemetry.sdk.metrics.internal.view.ViewRegistry
import io.opentelemetry.sdk.resources.Resource
import java.util.function.UnaryOperator

/** A clock that never moves: no wall-clock time in the tests. */
class FixedClock : Clock {
    override fun now(): Long = 1_000L
    override fun nanoTime(): Long = 1_000L
}

/** The attribute filter of a view that keeps every attribute; a named class rather than a lambda (addendum B3). */
class IdentityFilter : UnaryOperator<Attributes> {
    override fun apply(t: Attributes): Attributes = t
}

/** The two things a storage asks its reader: the temporality and the memory mode. */
class TestReader(private val temporality: AggregationTemporality, private val mode: MemoryMode) : MetricReader {
    override fun getAggregationTemporality(instrumentType: InstrumentType): AggregationTemporality = temporality
    override fun getMemoryMode(): MemoryMode = mode
    override fun register(registration: CollectionRegistration) {}
    override fun forceFlush(): CompletableResultCode = CompletableResultCode.ofSuccess()
    override fun shutdown(): CompletableResultCode = CompletableResultCode.ofSuccess()
}

/** Everything one storage test needs: the storage, two series, a context, and the collect arguments. */
class StorageFixture<T : PointData>(
    temporality: AggregationTemporality,
    mode: MemoryMode,
    instrument: InstrumentDescriptor,
    aggregator: Aggregator<T>,
) {
    private val key: AttributeKey<String> = AttributeKey.stringKey("series")
    val attrA: Attributes = Attributes.of(key, "a")
    val attrB: Attributes = Attributes.of(key, "b")
    val ctx: Context = Context.root()
    val resource: Resource = Resource.empty()
    val scope: InstrumentationScopeInfo = InstrumentationScopeInfo.create("hunt")
    val storage: DefaultSynchronousMetricStorage<T>

    init {
        // Fill the lazily cached hash codes before the checked execution (ImmutableKeyValuePairs.hashCode).
        attrA.hashCode()
        attrB.hashCode()
        val reader = RegisteredReader.create(TestReader(temporality, mode), ViewRegistry.create())
        val descriptor = MetricDescriptor.create(View.builder().build(), SourceInfo.noSourceInfo(), instrument)
        storage = DefaultSynchronousMetricStorage.create(
            reader, descriptor, aggregator, IdentityFilter(),
            MetricStorage.DEFAULT_MAX_CARDINALITY, FixedClock(), true,
        )
    }

    fun collect(): MetricData = storage.collect(resource, scope, 10L)

    companion object {
        fun longCounter(): InstrumentDescriptor =
            InstrumentDescriptor.create("c", "", "1", InstrumentType.COUNTER, InstrumentValueType.LONG, Advice.empty())

        fun doubleHistogram(): InstrumentDescriptor =
            InstrumentDescriptor.create("h", "", "1", InstrumentType.HISTOGRAM, InstrumentValueType.DOUBLE, Advice.empty())

        /** A long counter (sum aggregation, no exemplars). */
        fun longSum(temporality: AggregationTemporality, mode: MemoryMode): StorageFixture<LongPointData> {
            val instrument = longCounter()
            return StorageFixture(temporality, mode, instrument,
                LongSumAggregator(instrument, ExemplarReservoirFactory.noSamples(), mode))
        }

        /** An explicit-bucket histogram with one boundary, 4.0 (buckets (-inf, 4] and (4, +inf)), min/max on. */
        fun histogram(temporality: AggregationTemporality, mode: MemoryMode): StorageFixture<HistogramPointData> =
            StorageFixture(temporality, mode, doubleHistogram(),
                DoubleExplicitBucketHistogramAggregator(doubleArrayOf(4.0), true,
                    ExemplarReservoirFactory.noSamples(), mode))

        /**
         * Runs every code path of the tests once, sequentially, outside the checked executions, so that class
         * initialisers (EmptyMetricData.INSTANCE, AutoValue classes, MetricStorage.CARDINALITY_OVERFLOW...)
         * never run inside checked code (LINCHECK-OPEN-DEFECTS L16).
         */
        @JvmStatic
        fun warmUp() {
            if (warmedUp) return
            warmedUp = true
            for (mode in listOf(MemoryMode.IMMUTABLE_DATA, MemoryMode.REUSABLE_DATA)) {
                val f = longSum(AggregationTemporality.DELTA, mode)
                val bound = f.storage.bind(f.attrA)
                f.storage.recordLong(1, f.attrB, f.ctx)
                bound.recordLong(1, f.ctx)
                renderSums(f.collect(), f.attrA)
                f.storage.bind(f.attrB).recordLong(2, f.ctx)
                renderSums(f.collect(), f.attrA)
                renderSums(f.collect(), f.attrA)
                encodeSums(f.collect(), f.attrA)
                val h = histogram(AggregationTemporality.CUMULATIVE, mode)
                encodeHistogram(h.collect())
                h.storage.recordDouble(1.0, h.attrA, h.ctx)
                h.storage.recordDouble(7.0, h.attrA, h.ctx)
                encodeHistogram(h.collect())
            }
            val code = CompletableResultCode()
            val codes = java.util.ArrayList<CompletableResultCode>()
            codes.add(code)
            codes.add(CompletableResultCode())
            CompletableResultCode.ofAll(codes).isDone
            code.whenComplete(Runnable {})
            code.succeed()
            code.fail()
        }

        @Volatile private var warmedUp = false
    }
}

/** "-" for no data points, else the sums of series a and b collected by this call. */
fun renderSums(md: MetricData, attrA: Attributes): String {
    if (md === EmptyMetricData.getInstance()) return "-"
    var a = 0L
    var b = 0L
    for (p in md.data.points) {
        val lp = p as LongPointData
        if (lp.attributes === attrA) a += lp.value else b += lp.value
    }
    return "a=$a b=$b"
}

/**
 * -1 for no data points, else the sums of series a and b collected by this call as `100 * a + b`
 * (numbers instead of strings keep string building out of the checked execution).
 */
fun encodeSums(md: MetricData, attrA: Attributes): Long {
    if (md === EmptyMetricData.getInstance()) return -1L
    var a = 0L
    var b = 0L
    for (p in md.data.points) {
        val lp = p as LongPointData
        if (lp.attributes === attrA) a += lp.value else b += lp.value
    }
    return 100L * a + b
}

/**
 * -1 for no data points, else the single point as the decimal digits `count sum(2 digits) min max bucket0 bucket1`:
 * 2_09_1_8_1_1 is two measurements, sum 9, min 1, max 8, one in (-inf, 4] and one in (4, +inf).
 * Numbers instead of strings keep string building out of the checked execution; values in the tests are 1..8.
 */
fun encodeHistogram(md: MetricData): Long {
    if (md === EmptyMetricData.getInstance()) return -1L
    var code = 0L
    for (p in md.data.points) {
        val hp = p as HistogramPointData
        val min = if (hp.hasMin()) hp.min.toLong() else 0L
        val max = if (hp.hasMax()) hp.max.toLong() else 0L
        val counts = hp.counts
        code = code * 10_000_000L + ((((hp.count * 100 + hp.sum.toLong()) * 10 + min) * 10 + max) * 10 + counts[0]) * 10 + counts[1]
    }
    return code
}

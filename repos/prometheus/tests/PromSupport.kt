// prometheus/client_java 1.10.0 — helpers shared by the tests: metrics built from a configuration created in the
// test (not the static PrometheusProperties.get() singleton), comparable descriptions of snapshots, and a warm-up
// that runs the finding scenarios sequentially on the plain JVM before a model checker is attached.
// The warm-up prints what the sequential runs produce (PROM_PROBE lines, in every log).
import io.prometheus.metrics.config.MetricsProperties
import io.prometheus.metrics.config.PrometheusProperties
import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.core.metrics.Summary

/**
 * A configuration created by the caller, with exemplars disabled by default.
 * The builders' withoutExemplars() is not used: it is declared in the package-private StatefulMetric.Builder,
 * and a call to it from instrumented test code fails with IllegalAccessError under Lincheck.
 */
fun freshConfig(): PrometheusProperties = PrometheusProperties.builder()
    .defaultMetricsProperties(MetricsProperties.builder().exemplarsEnabled(false).build())
    .build()

/**
 * A summary without quantiles and without exemplars, with one label value "a" initialised.
 * A label is used so that the key of the data-point map is not the empty list, whose hashCode() is 1
 * (GUIDE-RUN2 §6: a hash code of 1 becomes 0 under the checker).
 */
fun newSummary(): Summary {
    val s = Summary.builder(freshConfig()).name("s").labelNames("k").build()
    s.initLabelValues("a")
    return s
}

/**
 * A native-only histogram, schema 0 (bucket boundaries ..., 4, 8, 16, ...), at most two native buckets,
 * no exemplars, no scheduled reset, one label value "a" initialised.
 * The scenarios only use bucket indexes >= 2, never the Integer key 1.
 */
fun newNativeHistogram(): Histogram {
    val h = Histogram.builder(freshConfig()).name("h").labelNames("k")
        .nativeOnly().nativeInitialSchema(0).nativeMaxNumberOfBuckets(2).build()
    h.initLabelValues("a")
    return h
}

/** An unlabelled counter without exemplars. */
fun newCounter(): Counter = Counter.builder(freshConfig()).name("c").build()

/** Count and sum of the single data point of a summary snapshot. */
fun describe(s: Summary): String {
    val dp = s.collect().dataPoints.single()
    return "n=" + dp.count + " sum=" + dp.sum
}

/** Schema, zero count, positive native buckets (index:count, in the snapshot's sorted order), count and sum. */
fun describe(h: Histogram): String {
    val dp = h.collect().dataPoints.single()
    val b = dp.nativeBucketsForPositiveValues
    val sb = StringBuilder()
    sb.append("s=").append(dp.nativeSchema).append(" z=").append(dp.nativeZeroCount).append(" b=[")
    for (i in 0 until b.size()) {
        if (i > 0) sb.append(',')
        sb.append(b.getBucketIndex(i)).append(':').append(b.getCount(i))
    }
    sb.append("] n=").append(dp.count).append(" sum=").append(dp.sum)
    return sb.toString()
}

/** Values of all data points of a counter snapshot. */
fun describe(c: Counter): String = c.collect().dataPoints.map { it.value }.toString()

/**
 * Initialises the library classes outside the model checker and prints the sequential results of the scenarios
 * the finding tests reason about.
 */
object PromWarmUp {
    init {
        val s = newSummary()
        s.labelValues("a").observe(1.0)
        println("PROM_PROBE summary observe(1.0): " + describe(s))

        // HistogramNativeScaleDownTest, order 8, 16, 64, 32 and 8, 16, 32, 64.
        for (order in listOf(listOf(8.0, 16.0, 64.0, 32.0), listOf(8.0, 16.0, 32.0, 64.0))) {
            val h = newNativeHistogram()
            for (v in order) h.labelValues("a").observe(v)
            println("PROM_PROBE histogram " + order + ": " + describe(h))
        }
        // FindingHistogramReplaySkipsScaleDownTest: 2^-4, 2^-5, then 2^-8 and 2^-10 in both orders.
        val a = 0.0625; val b = 0.03125; val c8 = 0.00390625; val c10 = 0.0009765625
        for (order in listOf(listOf(a, b, c8, c10), listOf(a, b, c10, c8), listOf(a, b, c8))) {
            val h = newNativeHistogram()
            for (v in order) h.labelValues("a").observe(v)
            println("PROM_PROBE histogram " + order + ": " + describe(h))
        }

        val c = newCounter()
        c.inc()
        c.clear()
        c.inc()
        println("PROM_PROBE counter inc, clear, inc: " + describe(c))
    }

    fun ensure() {}
}

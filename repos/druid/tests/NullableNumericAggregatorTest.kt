// Apache Druid, druid-processing 37.0.0 (both classes are byte-identical in 39.0.0 and on master) —
// org.apache.druid.query.aggregation.NullableNumericAggregator around LongMaxAggregator: exactly what
// NullableNumericAggregatorFactory.factorize() (NullableNumericAggregatorFactory.java:62-70) builds for a
// "longMax" metric.
//
// Contract (Aggregator.java:36-38): "During ingestion, OnheapIncrementalIndex uses instances of this class from
// multiple threads. In particular, ingestion threads call aggregate() simultaneously with query threads calling
// the various "get" methods. Instances of this class must be thread-safe."
//
// One ingestion thread aggregates the first non-null value of a row while a query thread reads the aggregate:
// the query thread may see null (before) or the value (after), nothing else.
import org.apache.druid.query.aggregation.Aggregator
import org.apache.druid.query.aggregation.LongMaxAggregator
import org.apache.druid.query.aggregation.NullableNumericAggregator
import org.apache.druid.query.monomorphicprocessing.RuntimeShapeInspector
import org.apache.druid.segment.LongColumnSelector
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** The metric column of the row being ingested; only the ingestion thread writes and reads it. */
class IngestedLongColumn : LongColumnSelector {
    private var current: Long = 0L
    private var currentIsNull: Boolean = true

    fun set(value: Long) {
        current = value
        currentIsNull = false
    }

    override fun getLong(): Long = current
    override fun isNull(): Boolean = currentIsNull
    override fun inspectRuntimeShape(inspector: RuntimeShapeInspector) {}
}

class NullableNumericAggregatorTest {
    private val column = IngestedLongColumn()
    private val aggregator: Aggregator = NullableNumericAggregator(LongMaxAggregator(column), column)

    /** The ingestion thread folds one row with a non-null metric value into the aggregate. */
    @Operation(nonParallelGroup = "ingestion")
    fun aggregate(value: Int) {
        column.set(value.toLong())
        aggregator.aggregate()
    }

    /** A query thread reads the aggregate (OnheapIncrementalIndex.getMetricObjectValue). */
    @Operation fun get(): Long? = aggregator.get() as Long?

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(NullableNumericAggregatorTest::aggregate, 5) }
                    thread { actor(NullableNumericAggregatorTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Loads the classes before the checker starts and records the sequential behaviour in the log.
            val test = NullableNumericAggregatorTest()
            val before = test.get()
            test.aggregate(5)
            println("HUNT_FACT sequential: get() before aggregate(5) = $before, after = ${test.get()}")
        }
    }
}

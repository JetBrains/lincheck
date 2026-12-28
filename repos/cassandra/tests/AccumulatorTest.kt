// Apache Cassandra 5.0.9 — org.apache.cassandra.utils.concurrent.Accumulator:
// plain array slots published through a volatile counter (presentCount).
import org.apache.cassandra.utils.concurrent.Accumulator
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * One adding thread, any number of readers.
 * With a single adder there is no "concurrent add", so the documented relaxation of add() does not apply
 * and every operation must be linearizable.
 */
@Param(name = "value", gen = IntGen::class, conf = "1:9")
@Param(name = "index", gen = IntGen::class, conf = "0:2")
class AccumulatorSingleWriterTest {
    private val acc = Accumulator<Int>(16)

    @Operation(nonParallelGroup = "writer") fun add(@Param(name = "value") v: Int) = acc.add(v)
    @Operation fun size(): Int = acc.size()
    @Operation fun isEmpty(): Boolean = acc.isEmpty
    @Operation fun get(@Param(name = "index") i: Int): Int? =
        try { acc.get(i) } catch (e: IndexOutOfBoundsException) { -1 }
    @Operation fun snapshot(): List<Int?> = acc.snapshot().toList()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Two concurrent adding threads. add() promises only that an item "will be visible once all concurrent adds
 * complete", so the readers run in the post part, after all adds have returned.
 * (Three adders and a reader concurrent with the adders are the subject of the two Finding tests.)
 */
class AccumulatorConcurrentAddsTest {
    private val acc = Accumulator<Int>(8)

    @Operation fun add(v: Int) = acc.add(v)
    @Operation fun size(): Int = acc.size()
    @Operation fun snapshot(): List<Int?> = acc.snapshot().toList()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                parallel {
                    thread { actor(AccumulatorConcurrentAddsTest::add, 1) }
                    thread { actor(AccumulatorConcurrentAddsTest::add, 2) }
                }
                post { actor(AccumulatorConcurrentAddsTest::size); actor(AccumulatorConcurrentAddsTest::snapshot) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(AccumulatorConcurrentAddsTest::add, 1); actor(AccumulatorConcurrentAddsTest::add, 3) }
                    thread { actor(AccumulatorConcurrentAddsTest::add, 2); actor(AccumulatorConcurrentAddsTest::add, 4) }
                }
                post { actor(AccumulatorConcurrentAddsTest::size); actor(AccumulatorConcurrentAddsTest::snapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

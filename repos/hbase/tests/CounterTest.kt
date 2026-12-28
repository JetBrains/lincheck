// HBase 2.6.7 (hbase-common) — the deprecated striped Counter, checked for linearizability under sequential
// consistency and under the relaxed Java memory model.
// add() CASes a volatile Cell.value; after a contended add it doubles the cell array: the new Cell[] is filled with
// plain stores and published through the final field of a new Container by a CAS of `containerRef`.
// get() sums the cells of the current Container; set() replaces the Container.
// Under the checker System.identityHashCode is constant, so every thread starts at the same cell and only a failed CAS
// moves an add to another cell (and triggers the expansion).
@file:Suppress("DEPRECATION")

import org.apache.hadoop.hbase.util.Counter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "delta", gen = IntGen::class, conf = "1:3")
class CounterTest {
    private val counter = Counter()

    @Operation fun add(@Param(name = "delta") d: Int) = counter.add(d.toLong())
    @Operation fun increment() = counter.increment()
    @Operation fun get(): Long = counter.get()
    @Operation fun set(@Param(name = "delta") v: Int) = counter.set(v.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two adds race on the first cell: the loser retries and doubles the cell array while the other thread
            // adds again and reads the sum.
            addCustomScenario {
                parallel {
                    thread { actor(CounterTest::add, 1); actor(CounterTest::add, 2) }
                    thread { actor(CounterTest::add, 3); actor(CounterTest::get) }
                }
                post { actor(CounterTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises Counter and its nested classes (static field updater) once, outside the model checker.
        init {
            val warm = Counter()
            warm.add(2); warm.increment(); warm.decrement()
            check(warm.get() == 2L)
            warm.set(5)
            check(warm.get() == 5L)
        }
    }
}

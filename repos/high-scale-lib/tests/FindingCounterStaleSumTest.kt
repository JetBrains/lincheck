// high-scale-lib 1.1.4 — Counter (ConcurrentAutoTable): a get() that races with an add() stores a sum that misses
// the add in the volatile _sum_cache, after the add has already checked the cache; every later get() returns it,
// also the adder's own get() ("it includes all counts made by the current thread").
import org.cliffc.high_scale_lib.Counter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCounterStaleSumTest {
    private val counter = Counter()

    @Operation fun add() = counter.add(1)
    @Operation fun get(): Long = counter.get()

    // One thread reads the counter while the other adds 1 and then reads it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCounterStaleSumTest::get) }
                    thread { actor(FindingCounterStaleSumTest::add); actor(FindingCounterStaleSumTest::get) }
                }
                post { actor(FindingCounterStaleSumTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises Counter and its CAT table once, outside the model checker.
        init {
            val warm = Counter()
            warm.add(1)
            check(warm.get() == 1L)
        }
    }
}

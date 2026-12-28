// Verifier's test for F1: the scenario of FindingCounterStaleSumTest without the final get(), so the only result
// that can fail is the adding thread's own get() missing its own add ("it includes all counts made by the current
// thread", ConcurrentAutoTable.java:55-57).
import org.cliffc.high_scale_lib.Counter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyCounterOwnAddTest {
    private val counter = Counter()

    @Operation fun add() = counter.add(1)
    @Operation fun get(): Long = counter.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyCounterOwnAddTest::get) }
                    thread { actor(VerifyCounterOwnAddTest::add); actor(VerifyCounterOwnAddTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = Counter()
            warm.add(1)
            check(warm.get() == 1L)
        }
    }
}

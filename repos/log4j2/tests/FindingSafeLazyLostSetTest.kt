// log4j-api 2.26.1 — Lazy.lazy(supplier) (LazyUtil.SafeLazy): set() does not take the lock, so a first value()
// that is computing the value at the same time overwrites the value that set() stored.
import org.apache.logging.log4j.util.Lazy
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSafeLazyLostSetTest {
    private val lazy: Lazy<IntArray> = Lazy.lazy(TableSupplier())

    @Operation fun first(): Int = lazy.value()[0]
    @Operation fun set(x: Int) = lazy.set(intArrayOf(x, x))

    // A fresh strict lazy value; one thread reads it for the first time while another sets it to [5, 5].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSafeLazyLostSetTest::first) }
                    thread { actor(FindingSafeLazyLostSetTest::set, 5) }
                }
                post { actor(FindingSafeLazyLostSetTest::first) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// log4j-api 2.26.1 — Lazy.pure(supplier) (LazyUtil.PureLazy) publishes the computed value through a plain field:
// a second thread can get the table another thread built and still read its default contents.
import org.apache.logging.log4j.util.Lazy
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Supplier

/**
 * Builds a small lookup table in a loop, the use case the Javadoc of `Lazy.pure` names
 * ("useful for building cache tables and other pure computations"); every table it returns is `[7, 8]`.
 */
class TableSupplier : Supplier<IntArray> {
    override fun get(): IntArray {
        val table = IntArray(2)
        for (i in table.indices) table[i] = 7 + i
        return table
    }
}

class FindingPureLazyUnsafePublicationTest {
    private val lazy: Lazy<IntArray> = Lazy.pure(TableSupplier())

    /** The first slot of the lazily built table: 7 in every sequential execution. */
    @Operation fun first(): Int = lazy.value()[0]

    // A fresh pure lazy value; two threads read the first slot of its table.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPureLazyUnsafePublicationTest::first) }
                    thread { actor(FindingPureLazyUnsafePublicationTest::first) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

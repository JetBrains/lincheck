// Vavr 1.1.0 — io.vavr.Lazy: get() is double-checked locking over two volatile fields (supplier, value)
// and a ReentrantLock (Lazy.java:171-187). The supplier returns a Box whose plain fields are set after its
// constructor, so a reader that got the reference without a happens-before edge could see them unset.
import io.vavr.Lazy
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Supplier

class Box {
    var a = 0
    var b = 0
}

/** Counts its evaluations: the n-th evaluation returns a Box (n, 10 n), so a second evaluation shows up as 220. */
class CountingSupplier : Supplier<Box> {
    private var calls = 0
    override fun get(): Box {
        calls++
        val box = Box()
        box.a = calls
        box.b = calls * 10
        return box
    }
}

class LazyTest {
    private val lazy: Lazy<Box> = Lazy.of(CountingSupplier())

    @Operation fun get(): Int {
        val box = lazy.get()
        return box.a * 100 + box.b
    }

    @Operation fun isEvaluated(): Boolean = lazy.isEvaluated()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1_000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads race into computeValue(); the second also takes the fast path afterwards.
            addCustomScenario {
                parallel {
                    thread { actor(LazyTest::get) }
                    thread { actor(LazyTest::isEvaluated); actor(LazyTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

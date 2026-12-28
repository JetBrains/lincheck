// spring-core 7.0.10 — org.springframework.util.function.SingletonSupplier: double-checked lazy initialisation.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.util.function.SingletonSupplier
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/** Returns the number of times it has been called: a second call is visible as the result 2. */
class CountingSupplier : Supplier<Int?> {
    private val calls = AtomicInteger()
    override fun get(): Int? = calls.incrementAndGet()
}

class NullSupplier : Supplier<Int?> {
    override fun get(): Int? = null
}

/**
 * "A Supplier decorator that caches a singleton result": the wrapped supplier must run at most once
 * and every `get()` must return its one result.
 * `lazy` uses the instance supplier, `fallback` an instance supplier that returns `null` and
 * therefore the default supplier.
 * (The suppliers are named classes: a lambda that captures the test instance trips the checker,
 * see ToolGapLambdaCaptureTest.)
 */
class SingletonSupplierTest {
    private val lazy: SingletonSupplier<Int?> = SingletonSupplier.of(CountingSupplier())
    private val fallback = SingletonSupplier<Int?>(NullSupplier(), CountingSupplier())

    @Operation fun get(): Int? = lazy.get()
    @Operation fun obtain(): Int = lazy.obtain()
    @Operation fun getWithDefault(): Int? = fallback.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 2000
            threads = 3
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

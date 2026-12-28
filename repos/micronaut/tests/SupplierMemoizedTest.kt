// Micronaut core 4.10.37 — io.micronaut.core.util.SupplierUtil.memoized / memoizedNonEmpty ("Caches the result of
// supplier in a thread safe manner"): double-checked locking with a volatile `initialized` flag and a plain
// `value` field. The supplied Box gets its plain field set after construction, so a reader that saw the object
// through a racy publication could see 0; a supplier called twice would show up as a value of 2.
import io.micronaut.core.util.SupplierUtil
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Supplier

class Box {
    var v = 0
}

/** Returns a new Box holding the number of calls so far (1 on the first call). */
class CountingBoxSupplier : Supplier<Box> {
    private var calls = 0
    override fun get(): Box {
        calls++
        val b = Box()
        b.v = calls
        return b
    }
}

/** Returns null on the first call (not cached by memoizedNonEmpty), then a Box holding the call count. */
class NullFirstBoxSupplier : Supplier<Box?> {
    private var calls = 0
    override fun get(): Box? {
        calls++
        if (calls == 1) return null
        val b = Box()
        b.v = calls
        return b
    }
}

class SupplierMemoizedTest {
    private val memo = SupplierUtil.memoized(CountingBoxSupplier())
    private val memoNonEmpty = SupplierUtil.memoizedNonEmpty(NullFirstBoxSupplier())

    @Operation fun get(): Int = memo.get().v
    @Operation fun getNonEmpty(): Int = memoNonEmpty.get()?.v ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { MicronautWarmUp.ensure() } }
}

// Guava 33.8.0-jre — com.google.common.base.Suppliers.memoize: double-checked locking with a plain `value` field.
//
// Contract: "The returned supplier is thread-safe. The delegate's get() method will be invoked at most once
// unless the underlying get() throws an exception."
// MemoizingSupplier (serializable delegates) guards the plain `value` with the volatile `initialized`
// ("value does not need to be volatile; visibility piggy-backs on volatile read of initialized");
// NonSerializableMemoizingSupplier guards it with the volatile `delegate` field.
import com.google.common.base.Supplier
import com.google.common.base.Suppliers
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.Serializable
import java.util.concurrent.atomic.AtomicInteger

/** Returns the number of times it has been called: a second call of the delegate shows up as the result 2. */
class CountingSupplier(private val calls: AtomicInteger) : Supplier<Int> {
    override fun get(): Int = calls.incrementAndGet()
}

class SerializableCountingSupplier(private val calls: AtomicInteger) : Supplier<Int>, Serializable {
    override fun get(): Int = calls.incrementAndGet()
}

class SuppliersMemoizeTest {
    private val serializable: Supplier<Int> = Suppliers.memoize(SerializableCountingSupplier(AtomicInteger()))
    private val nonSerializable: Supplier<Int> = Suppliers.memoize(CountingSupplier(AtomicInteger()))

    init {
        check(serializable.javaClass.simpleName == "MemoizingSupplier") { serializable.javaClass.name }
        check(nonSerializable.javaClass.simpleName == "NonSerializableMemoizingSupplier") { nonSerializable.javaClass.name }
    }

    @Operation fun getSerializable(): Int = serializable.get()
    @Operation fun getNonSerializable(): Int = nonSerializable.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 2000
            threads = 3
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

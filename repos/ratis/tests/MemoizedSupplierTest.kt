// Apache Ratis 3.3.1 — MemoizedSupplier (MemoizedBase.init): double-checked locking on a volatile field.
// The initializer builds a Box whose `payload` is a plain field written after construction, so a reader on the
// unlocked fast path sees it only through the volatile publication of `value`; the box id counts initializer calls.
// get() returns id * 100 + payload: 141 is right, 100 would be a box seen without its payload, 242 a second init.
import org.apache.ratis.util.MemoizedSupplier
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Supplier

class Box(val id: Int) {
    var payload = 0
}

/** Counts its calls in a plain field: MemoizedBase calls it only under its monitor. */
class CountingInitializer : Supplier<Box> {
    private var calls = 0
    override fun get(): Box {
        calls++
        val b = Box(calls)
        b.payload = 40 + calls
        return b
    }
}

class MemoizedSupplierTest {
    private val memo = MemoizedSupplier.valueOf(CountingInitializer())

    @Operation
    fun get(): Int {
        val b = memo.get()
        return b.id * 100 + b.payload
    }

    @Operation
    fun isInitialized(): Boolean = memo.isInitialized

    @Operation
    fun initializedValue(): Int = try {
        val b = memo.initializedValue
        b.id * 100 + b.payload
    } catch (e: NullPointerException) {
        -1
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            // One thread initialises; the other reads through the unlocked paths first, then through get().
            addCustomScenario {
                parallel {
                    thread { actor(MemoizedSupplierTest::get) }
                    thread { actor(MemoizedSupplierTest::initializedValue); actor(MemoizedSupplierTest::get) }
                }
                post { actor(MemoizedSupplierTest::initializedValue) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = MemoizedSupplier.valueOf(CountingInitializer())
            check(!warm.isInitialized && warm.get().id == 1 && warm.get().id == 1 && warm.initializedValue.payload == 41)
        }
    }
}

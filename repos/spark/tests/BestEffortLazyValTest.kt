// Apache Spark 4.3.0 — org.apache.spark.util.BestEffortLazyVal and TransientBestEffortLazyVal: lock-free lazy values,
// a volatile `cached` field set with VarHandle.compareAndSet(this, null, newValue) (BestEffortLazyVal.java:63-76,
// TransientBestEffortLazyVal.java:69-78); BestEffortLazyVal also clears its volatile `compute` afterwards (line 73).
// Contract (class Javadoc, BestEffortLazyVal.java:25-28): "If there are concurrent initializations then the
// `compute()` function may be invoked multiple times. However, only a single `compute()` result will be stored and
// all readers will receive the same result object instance." Each compute() builds a new Box and sets its plain
// field after the constructor; every apply() must return the instance that the first apply() of the invocation
// returned (checked with an AtomicReference after apply() has returned), with its field set.
import org.apache.spark.util.BestEffortLazyVal
import org.apache.spark.util.TransientBestEffortLazyVal
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class Box {
    var value = 0
}

class NewBox : scala.runtime.AbstractFunction0<Box>() {
    override fun apply(): Box {
        val b = Box()
        b.value = 42
        return b
    }
}

class BestEffortLazyValTest {
    private val lazyVal = BestEffortLazyVal<Box>(NewBox())
    private val transientLazyVal = TransientBestEffortLazyVal<Box>(NewBox())
    private val first = AtomicReference<Box?>()
    private val firstTransient = AtomicReference<Box?>()

    private fun observe(b: Box, firstSeen: AtomicReference<Box?>): String {
        firstSeen.compareAndSet(null, b)
        return if (b !== firstSeen.get()) "another instance" else "value=${b.value}"
    }

    @Operation fun apply(): String = observe(lazyVal.apply(), first)
    @Operation fun applyTransient(): String = observe(transientLazyVal.apply(), firstTransient)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 3
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Runs the static initialisers (MethodHandles.lookup().findVarHandle) outside the model checker.
        init {
            check(BestEffortLazyVal<Box>(NewBox()).apply().value == 42)
            check(TransientBestEffortLazyVal<Box>(NewBox()).apply().value == 42)
        }
    }
}

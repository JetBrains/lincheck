// Tool gap G2, reduced by the verifier: no Clojure, no logseq code.
//
// The classic checker instruments classes lazily. A class is instrumented when the analysed code reads one of its static
// fields, calls one of its static methods or allocates one of its instances, and the class of a value read from a
// static field is instrumented too; the values read from instance fields, and the receivers of instance-method calls,
// are not (ManagedStrategy.afterReadField / beforeMethodCall, LincheckInstrumentation.ensureClassHierarchyIsTransformed).
// So an object created before the run and reached only through an instance field (here: static HOLDER, then the field
// `counter`) keeps an uninstrumented class: its plain read-modify-write is not a switch point, and the classic
// checker cannot interleave inside it. The experimental checker instruments the whole object graph of every value read
// (EventStructureMemoryTracker.interceptReadResult -> ensureObjectIsTransformed), so `sc` finds the lost update.
//
// In logseq the macro function and its `clojure.lang.Volatile` registry are reached the same way
// (Logseq.ORIGINAL, then the instance fields `macro` / `registry` of DefkeywordsImpl), see ToolGapClassicEmptyRegistryTest.
//
// Expected: Indirect.classic PASS (false negative), Indirect.sc FAIL (results 1 || 1), Direct.classic FAIL (control:
// the same counter read from a static field gets its class instrumented).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A counter whose increment is a plain read followed by a plain write: two concurrent increments can both return 1. */
class ToolGapPlainCounter {
    private var value = 0
    fun incrementAndGet(): Int { val v = value; value = v + 1; return v + 1 }
    fun reset() { value = 0 }
}

class ToolGapCounterHolder {
    val counter = ToolGapPlainCounter()
}

object ToolGapGlobals {
    /** Reached by [ToolGapClassicUninstrumentedFieldTest]: static field, then the instance field `counter`. */
    val HOLDER = ToolGapCounterHolder()
    /** Reached by [ToolGapClassicUninstrumentedFieldControlTest]: the counter itself in a static field. */
    val COUNTER = ToolGapPlainCounter()
}

private fun toolGapOptions(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
    modelChecking()
    scenarioGeneration {
        randomScenarios = 0
        invocationsPerScenario = 10_000
        addCustomScenario {
            parallel {
                thread { actor(op) }
                thread { actor(op) }
            }
        }
    }
}

class ToolGapClassicUninstrumentedFieldTest {
    // Both objects are created before the run (as Logseq's registry and macro are).
    companion object { init { ToolGapGlobals.HOLDER.counter.reset(); ToolGapGlobals.COUNTER.reset() } }

    init { ToolGapGlobals.HOLDER.counter.reset() }

    @Operation fun inc(): Int = ToolGapGlobals.HOLDER.counter.incrementAndGet()

    @Test fun classic() = Lincheck.runConcurrentTest(toolGapOptions(ToolGapClassicUninstrumentedFieldTest::inc), this::class.java)
    @Test fun sc() = toolGapOptions(ToolGapClassicUninstrumentedFieldTest::inc).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = toolGapOptions(ToolGapClassicUninstrumentedFieldTest::inc).model(Model.JMM).checkOrFail(this::class.java)
}

class ToolGapClassicUninstrumentedFieldControlTest {
    companion object { init { ToolGapGlobals.HOLDER.counter.reset(); ToolGapGlobals.COUNTER.reset() } }

    init { ToolGapGlobals.COUNTER.reset() }

    @Operation fun inc(): Int = ToolGapGlobals.COUNTER.incrementAndGet()

    @Test fun classic() = Lincheck.runConcurrentTest(toolGapOptions(ToolGapClassicUninstrumentedFieldControlTest::inc), this::class.java)
    @Test fun sc() = toolGapOptions(ToolGapClassicUninstrumentedFieldControlTest::inc).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = toolGapOptions(ToolGapClassicUninstrumentedFieldControlTest::inc).model(Model.JMM).checkOrFail(this::class.java)
}

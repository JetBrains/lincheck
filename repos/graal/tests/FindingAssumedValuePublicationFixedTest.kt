// Verifier's control for F2: the same scenario as FindingAssumedValuePublicationTest, run on a test-only copy of
// com.oracle.truffle.api.utilities.AssumedValue (truffle-api 25.6.5.1) whose only change is that `value` is volatile.
// Expected: jmm PASS. It shows that the jmm failure of the original comes from the plain `value` field alone.
import com.oracle.truffle.api.Assumption
import com.oracle.truffle.api.CompilerDirectives
import com.oracle.truffle.api.Truffle
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater

/** AssumedValue.java:62-128 with `@Volatile` on `value` (line 67); the rest is unchanged. */
class AssumedValueFixed<T>(private val name: String?, initialValue: T) {
    @Volatile private var value: T = initialValue
    @Volatile @JvmField var assumption: Assumption = Truffle.getRuntime().createAssumption(name)

    fun get(): T {
        val assumption = this.assumption
        if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(assumption)) {
            if (!assumption.isValid) {
                CompilerDirectives.transferToInterpreterAndInvalidate()
            }
        }
        return value
    }

    fun set(newValue: T) {
        value = newValue
        val newAssumption = Truffle.getRuntime().createAssumption(name)
        val oldAssumption = ASSUMPTION_UPDATER.getAndSet(this, newAssumption)
        oldAssumption.invalidate()
    }

    companion object {
        private val ASSUMPTION_UPDATER: AtomicReferenceFieldUpdater<AssumedValueFixed<*>, Assumption> =
            AtomicReferenceFieldUpdater.newUpdater(AssumedValueFixed::class.java, Assumption::class.java, "assumption")
    }
}

class FindingAssumedValuePublicationFixedTest {
    private val box = Box(0)
    private val value = AssumedValueFixed<Box?>("box", null)

    @Operation fun publish() {
        box.x = 42
        value.set(box)
    }

    @Operation fun observe(): Int = value.get()?.x ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAssumedValuePublicationFixedTest::publish) }
                    thread { actor(FindingAssumedValuePublicationFixedTest::observe) }
                }
                post { actor(FindingAssumedValuePublicationFixedTest::observe) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { TruffleWarmUp.run() }
    }
}

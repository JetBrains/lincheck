// GraalVM Truffle 25.6.5.1 — com.oracle.truffle.api.utilities.AssumedValue: the value is a plain field that
// "behaves as volatile by piggybacking on Assumption semantics" (AssumedValue.java:66). set() writes the value and
// then swaps the assumption with getAndSet; get() reads the volatile assumption and then the plain value.
// The writer prepares an existing object and publishes it with set(); a reader that gets the object must see it
// prepared, as it would through a volatile field.
import com.oracle.truffle.api.utilities.AssumedValue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A mutable language-level object (one plain field). */
class Box(@JvmField var x: Int)

class FindingAssumedValuePublicationTest {
    private val box = Box(0)
    private val value = AssumedValue<Box?>("box", null)

    /** Prepares the object, then publishes it. */
    @Operation fun publish() {
        box.x = 42
        value.set(box)
    }

    /** -1: not published yet; otherwise the field of the published object. */
    @Operation fun observe(): Int = value.get()?.x ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAssumedValuePublicationTest::publish) }
                    thread { actor(FindingAssumedValuePublicationTest::observe) }
                }
                post { actor(FindingAssumedValuePublicationTest::observe) }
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

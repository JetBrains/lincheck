// util-core 24.2.0 — Promise.become: an interrupt raised on `b` while `a.become(b)` is linking it is overwritten
// by b's older interrupt ("latest-interrupt wins" broken).
//
// Contract (Future.scala:1579-1583, `raise`): "Interrupts are one-shot and latest-interrupt wins. That is, the last
// interrupt to have been raised is delivered exactly once to the Promise responsible for making progress on the
// future". `become` (Promise.scala:701-742): "`this` and `other` are the ''same''. [...] `this` must be unsatisfied
// at the time of the call, and not race with any other setters." Here `a` is unsatisfied and nobody sets it;
// `b` is only interrupted, which is not a setter, and no interrupt handler is installed.
//
// Cause (Promise.scala:905-907, `link`, case Interrupted): `b` is first CASed to Linked(a), and only then is b's
// old signal re-raised on `a` with `target.raise0(s.signal, s.waitq)`. A raise on `b` in between follows the link
// and interrupts `a` (line 620), and then the old signal replaces the newer one (lines 622-624).
import com.twitter.util.Promise
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPromiseBecomeInterruptTest {
    private val a = Promise<Int>()
    private val b = Promise<Int>()

    @Operation fun raiseB1() = b.raise(Intr("b1"))
    @Operation fun raiseB2() = b.raise(Intr("b2"))
    @Operation fun becomeAB() = a.become(b)
    @Operation fun interruptedA(): String? = a.isInterrupted().toNullable()?.message
    @Operation fun interruptedB(): String? = b.isInterrupted().toNullable()?.message

    // `b` was interrupted with b1; then `a.become(b)` races with a second interrupt b2.
    // Every sequential order ends with b2 recorded on both promises.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingPromiseBecomeInterruptTest::raiseB1) }
                parallel {
                    thread { actor(FindingPromiseBecomeInterruptTest::becomeAB) }
                    thread { actor(FindingPromiseBecomeInterruptTest::raiseB2) }
                }
                post {
                    actor(FindingPromiseBecomeInterruptTest::interruptedA)
                    actor(FindingPromiseBecomeInterruptTest::interruptedB)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TwitterWarmUp.ensure() } }
}

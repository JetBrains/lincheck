// Verifier's test for F1 (util-core 24.2.0): what the interrupt handlers of a flatMap-shaped chain receive when
// `a.become(b)` races with a second interrupt on `b`. Run under `classic` only (handlers need Local, tool gap G1).
//
// Shape: `a` is the promise of a flatMap stage (`Promise.interrupts(parent)`, as in `transform`, Promise.scala:437);
// its continuation runs `a.become(b)` (Promise.scala:255). `b` was interrupted with b1 before (init part), and is
// interrupted with b2 while `a` becomes it. Afterwards the next stage links in: `b.become(c)`, where `c` is the next
// producer with an interrupt handler. The contract (Future.scala:1579-1583): "the last interrupt to have been raised
// is delivered exactly once to the Promise responsible for making progress on the future (multiple such promises may
// be involved in `flatMap` chains)".
//
// Sequential orders: become first -> parent=b1, a=b2, c's handler gets b2;
//                    raise(b2) first -> parent=b2, a=b2, c's handler gets b2.
import com.twitter.util.Promise
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** An interrupt handler that records the messages of the interrupts it receives, comma-separated. */
class RecordingInterruptHandler : scala.runtime.AbstractFunction1<Throwable, scala.runtime.BoxedUnit>() {
    var seen: String = ""

    override fun apply(t: Throwable): scala.runtime.BoxedUnit {
        seen = if (seen.isEmpty()) t.message!! else seen + "," + t.message
        return scala.runtime.BoxedUnit.UNIT
    }

    fun asPartialFunction(): scala.PartialFunction<Throwable, scala.runtime.BoxedUnit> =
        scala.`PartialFunction$`.`MODULE$`.fromFunction(this)
}

class FindingPromiseBecomeInterruptHandlerTest {
    private val parent = Promise<Int>()
    private val a = Promise.interrupts<Int>(parent)
    private val b = Promise<Int>()
    private val producer = RecordingInterruptHandler()
    private val c = Promise<Int>(producer.asPartialFunction())

    @Operation fun raiseB1() = b.raise(Intr("b1"))
    @Operation fun raiseB2() = b.raise(Intr("b2"))
    @Operation fun becomeAB() = a.become(b)
    @Operation fun interruptedParent(): String? = parent.isInterrupted().toNullable()?.message
    @Operation fun interruptedA(): String? = a.isInterrupted().toNullable()?.message

    /** The next stage links in; returns what the next producer's interrupt handler received. */
    @Operation fun becomeBC(): String {
        b.become(c)
        return producer.seen
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingPromiseBecomeInterruptHandlerTest::raiseB1) }
                parallel {
                    thread { actor(FindingPromiseBecomeInterruptHandlerTest::becomeAB) }
                    thread { actor(FindingPromiseBecomeInterruptHandlerTest::raiseB2) }
                }
                post {
                    actor(FindingPromiseBecomeInterruptHandlerTest::interruptedParent)
                    actor(FindingPromiseBecomeInterruptHandlerTest::interruptedA)
                    actor(FindingPromiseBecomeInterruptHandlerTest::becomeBC)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TwitterWarmUp.ensure() } }
}

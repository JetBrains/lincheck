// util-core 24.2.0 — com.twitter.util.Promise: the lock-free state machine of Future
// (Waiting / Transforming / Interrupted / Done / Linked; one volatile `state` field, Unsafe CAS).
//
// Contract (Promise.scala:403-416): "Promises are concurrency-safe, using lock-free operations throughout."
// `updateIfEmpty` (lines 794-803): "@return true only if the result is updated, false if it was already set."
// `become` (lines 701-742): "`become` declares an equivalence relation: `this` and `other` are the ''same''.
// [...] Note that `this` must be unsatisfied at the time of the call, and not race with any other setters."
// So `a.become(b)` never races with a setter of `a` here; `b` may be set or interrupted concurrently.
//
// Only operations that run no continuation and install no interrupt handler are used: those go through
// Local.save() (a ThreadLocal of the checker's worker threads) and the global LocalScheduler.
// The scenarios target the CAS retry paths of updateIfEmpty, raise, link and forwardInterruptsTo.
import com.twitter.util.Promise
import com.twitter.util.Return
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class PromiseTest {
    private val a = Promise<Int>()
    private val b = Promise<Int>()

    // The shape of `transform`/`flatMap` (Promise.scala:436-443, 253-261): `p` forwards interrupts to its parent
    // until it `become`s the next future `c`, which forwards interrupts to `d`.
    private val parent = Promise<Int>()
    private val p = Promise.interrupts<Int>(parent)
    private val d = Promise<Int>()
    private val c = Promise.interrupts<Int>(d)

    @Operation fun setA(v: Int): Boolean = a.updateIfEmpty(Return(v))
    @Operation fun setB(v: Int): Boolean = b.updateIfEmpty(Return(v))
    @Operation fun pollA(): Int? = a.poll().valueOrNull()
    @Operation fun pollB(): Int? = b.poll().valueOrNull()
    @Operation fun raiseA() = a.raise(Intr("a"))
    @Operation fun raiseB() = b.raise(Intr("b"))
    @Operation fun interruptedA(): String? = a.isInterrupted().toNullable()?.message
    @Operation fun interruptedB(): String? = b.isInterrupted().toNullable()?.message
    @Operation fun becomeAB() = a.become(b)
    @Operation fun raiseP() = p.raise(Intr("p"))
    @Operation fun becomePC() = p.become(c)
    @Operation fun interruptedD(): String? = d.isInterrupted().toNullable()?.message
    @Operation fun interruptedParent(): String? = parent.isInterrupted().toNullable()?.message

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // Two setters: exactly one succeeds and both threads then read its value.
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::setA, 1); actor(PromiseTest::pollA) }
                    thread { actor(PromiseTest::setA, 2); actor(PromiseTest::pollA) }
                }
            }
            // A setter against an interrupt: the value wins, the interrupt is dropped once the promise is done.
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::setA, 1) }
                    thread { actor(PromiseTest::raiseA); actor(PromiseTest::pollA) }
                }
                post { actor(PromiseTest::interruptedA); actor(PromiseTest::pollA) }
            }
            // `a.become(b)` while `b` is satisfied: the value must reach `a` whichever comes first.
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::becomeAB); actor(PromiseTest::pollA) }
                    thread { actor(PromiseTest::setB, 5); actor(PromiseTest::pollB) }
                }
                post { actor(PromiseTest::pollA) }
            }
            // The flatMap promise is interrupted while it becomes the next future: `d` must get the interrupt.
            // (Second run: moved before the next scenario, which fails and ends the check; run 1 logs are
            // out/logs/PromiseTest.run1.*.log.)
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::raiseP) }
                    thread { actor(PromiseTest::becomePC) }
                }
                post { actor(PromiseTest::interruptedD); actor(PromiseTest::interruptedParent) }
            }
            // `a.become(b)` while `b` is interrupted: the interrupt must reach `a` (fails: finding F1).
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::becomeAB); actor(PromiseTest::interruptedA) }
                    thread { actor(PromiseTest::raiseB); actor(PromiseTest::interruptedB) }
                }
                post { actor(PromiseTest::interruptedA) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TwitterWarmUp.ensure() } }
}

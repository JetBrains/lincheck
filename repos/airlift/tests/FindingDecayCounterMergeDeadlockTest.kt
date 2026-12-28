// airlift stats 305 — DecayCounter (@ThreadSafe): merge(other) is a synchronized method that also locks the other
// counter (DecayCounter.java:69-87), so a.merge(b) and b.merge(a) take the two monitors in opposite orders.
import io.airlift.stats.DecayCounter
import io.airlift.stats.ExponentialDecay
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDecayCounterMergeDeadlockTest {
    private val ticker = ManualTicker()
    private val a = DecayCounter(ExponentialDecay.oneMinute(), ticker)
    private val b = DecayCounter(ExponentialDecay.oneMinute(), ticker)

    @Operation fun addA(v: Int) = a.add(v.toLong())
    @Operation fun addB(v: Int) = b.add(v.toLong())
    @Operation fun mergeBIntoA() = a.merge(b)
    @Operation fun mergeAIntoB() = b.merge(a)
    @Operation fun countA(): Double = a.count
    @Operation fun countB(): Double = b.count

    // Sequentially: (countA, countB) = (2, 3) or (3, 2).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial {
                    actor(FindingDecayCounterMergeDeadlockTest::addA, 1)
                    actor(FindingDecayCounterMergeDeadlockTest::addB, 1)
                }
                parallel {
                    thread { actor(FindingDecayCounterMergeDeadlockTest::mergeBIntoA) }
                    thread { actor(FindingDecayCounterMergeDeadlockTest::mergeAIntoB) }
                }
                post {
                    actor(FindingDecayCounterMergeDeadlockTest::countA)
                    actor(FindingDecayCounterMergeDeadlockTest::countB)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the classes once, outside the model checker.
        init {
            val t = ManualTicker()
            val x = DecayCounter(ExponentialDecay.oneMinute(), t)
            val y = DecayCounter(ExponentialDecay.oneMinute(), t)
            x.add(1); y.add(1)
            x.merge(y); y.merge(x)
            check(x.count > 0 && y.count > 0)
        }
    }
}

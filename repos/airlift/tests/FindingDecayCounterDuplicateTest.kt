// airlift stats 305 — DecayCounter (@ThreadSafe): add/getCount/merge/reset are synchronized, but duplicate()
// reads the two state fields, count and landmarkInSeconds, without the monitor (DecayCounter.java:54-57).
// An add() that crosses the 50-second rescale threshold rewrites both fields (lines 89-94, then 66):
// a concurrent duplicate() can copy the new count with the old landmark, or the old count with the new one.
import io.airlift.stats.DecayCounter
import io.airlift.stats.ExponentialDecay
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDecayCounterDuplicateTest {
    private val ticker = ManualTicker()
    private val counter = DecayCounter(ExponentialDecay.oneMinute(), ticker)

    @Operation fun add(v: Int) = counter.add(v.toLong())
    /** Moves the clock to the rescale threshold (50 s after the landmark). */
    @Operation fun advance50() = ticker.advanceSeconds(50)
    @Operation fun count(): Double = counter.count
    @Operation fun duplicateCount(): Double = counter.duplicate().count

    // Count 1 at landmark 0, clock at 50 s: the next add() rescales. Sequentially duplicateCount() returns
    // e^(-50/60) = 0.4346 (before the add) or 1.4346 (after it).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial {
                    actor(FindingDecayCounterDuplicateTest::add, 1)
                    actor(FindingDecayCounterDuplicateTest::advance50)
                }
                parallel {
                    thread { actor(FindingDecayCounterDuplicateTest::add, 1) }
                    thread { actor(FindingDecayCounterDuplicateTest::duplicateCount) }
                }
                post { actor(FindingDecayCounterDuplicateTest::count) }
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
            val c = DecayCounter(ExponentialDecay.oneMinute(), t)
            c.add(1)
            t.advanceSeconds(50)
            c.add(1)
            c.merge(c.duplicate())
            check(c.count > 0)
        }
    }
}

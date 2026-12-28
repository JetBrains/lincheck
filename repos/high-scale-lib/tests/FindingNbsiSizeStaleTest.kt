// high-scale-lib 1.1.4 — NonBlockingSetInt.size() counts with a Counter: the stale sum cache of
// FindingCounterStaleSumTest makes size() miss the calling thread's own add ("Updates due to the calling thread are
// immediately visible to calling thread").
import org.cliffc.high_scale_lib.NonBlockingSetInt
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingNbsiSizeStaleTest {
    private val set = NonBlockingSetInt()
    // The Set interface view avoids Kotlin's add(int)/add(Integer) overload ambiguity; it ends in add(int).
    private val view: MutableSet<Int> = set

    @Operation fun add(x: Int): Boolean = view.add(x)
    @Operation fun size(): Int = set.size

    // One thread reads the size while the other adds an element and then reads the size.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingNbsiSizeStaleTest::size) }
                    thread { actor(FindingNbsiSizeStaleTest::add, 1); actor(FindingNbsiSizeStaleTest::size) }
                }
                post { actor(FindingNbsiSizeStaleTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm: MutableSet<Int> = NonBlockingSetInt()
            warm.add(1); warm.add(100)
            check(warm.size == 2 && warm.contains(1) && warm.remove(100))
        }
    }
}

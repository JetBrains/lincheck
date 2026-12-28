// Bazel master @241f456c — MultisetSemaphore with maxNumUniqueValues = 1: two threads call acquireAll({2}).
// Whichever comes second finds 2 already in the multiset and, by the contract (MultisetSemaphore.java:34-43), needs no
// permit. NaiveMultisetSemaphore counts the needed permits under its lock (line 153) but acquires them outside it
// (line 156): when both threads count before either adds the value, both try to take the single permit, and the
// loser blocks in Semaphore.acquire(1) until the winner releases 2, which this scenario never does.
import com.google.devtools.build.lib.concurrent.MultisetSemaphore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMultisetSemaphoreSpuriousBlockTest {
    private val semaphore = MultisetSemaphore.newBuilder().maxNumUniqueValues(1).build<Int>()

    @Operation fun acquire(x: Int) = semaphore.acquireAll(java.util.Collections.singleton(x))
    @Operation fun release(x: Int) = semaphore.releaseAll(java.util.Collections.singleton(x))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingMultisetSemaphoreSpuriousBlockTest::acquire, 2) }
                    thread { actor(FindingMultisetSemaphoreSpuriousBlockTest::acquire, 2) }
                }
                post {
                    actor(FindingMultisetSemaphoreSpuriousBlockTest::release, 2)
                    actor(FindingMultisetSemaphoreSpuriousBlockTest::release, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

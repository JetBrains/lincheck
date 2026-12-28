// Bazel master @241f456c — MultisetSemaphore (lib/concurrent), the K-unique-values semaphore of the query
// visitors (DepsUnboundedVisitor, RdepsVisitorUtils, SkyQueryEnvironment). newBuilder().build() returns
// NaiveMultisetSemaphore: acquireAll() counts the values not yet in the multiset under a lock, acquires that many
// permits from a java.util.concurrent.Semaphore OUTSIDE the lock, then recounts under the lock and retries if the
// count changed (MultisetSemaphore.java:150-175); releaseAll() releases one permit per value whose multiplicity drops
// to zero (lines 185-195).
//
// Contract (lines 34-43): acquireAll "atomically" computes m, the number of values not in the multiset, adds the
// values, blocks until m permits are available and acquires them. A value that is already held needs no permit.
// Custom scenarios only: releaseAll() may only be called for values held ("Assumes that this MultisetSemaphore has
// already given out permits", lines 59-60), and no sequential order of a scenario may block (the sequential
// specification is the test class itself).
import com.google.devtools.build.lib.concurrent.MultisetSemaphore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class MultisetSemaphoreTest {
    // K = 1: at most one unique value at a time.
    private val semaphore = MultisetSemaphore.newBuilder().maxNumUniqueValues(1).build<Int>()

    @Operation fun acquire(x: Int) = semaphore.acquireAll(java.util.Collections.singleton(x))
    @Operation fun release(x: Int) = semaphore.releaseAll(java.util.Collections.singleton(x))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // The holder releases while another thread acquires and releases the same value; afterwards the single
            // permit must be free again (acquire(3) would block forever on a leaked permit).
            addCustomScenario {
                initial { actor(MultisetSemaphoreTest::acquire, 2) }
                parallel {
                    thread { actor(MultisetSemaphoreTest::release, 2) }
                    thread { actor(MultisetSemaphoreTest::acquire, 2); actor(MultisetSemaphoreTest::release, 2) }
                }
                post { actor(MultisetSemaphoreTest::acquire, 3) }
            }
            // Two threads acquire the same value: whichever comes second finds it held and needs no permit.
            addCustomScenario {
                parallel {
                    thread { actor(MultisetSemaphoreTest::acquire, 2) }
                    thread { actor(MultisetSemaphoreTest::acquire, 2) }
                }
                post {
                    actor(MultisetSemaphoreTest::release, 2)
                    actor(MultisetSemaphoreTest::release, 2)
                    actor(MultisetSemaphoreTest::acquire, 3)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

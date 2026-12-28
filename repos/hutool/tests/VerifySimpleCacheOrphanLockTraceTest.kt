// Verifier's re-run of F5 with a complete trace. The scenario and the code path are those of
// FindingSimpleCacheOrphanLockTest, but the operation calls the three-argument get(key, null, supplier), which
// get(key, supplier) only delegates to (SimpleCache.java:85-87). That leaves a chain of two calls named get instead of
// three: Lincheck's report folds same-named nested calls and drops the events of every call in the middle of the
// chain (G1, ToolGapRecursiveTraceTest), so with three levels the printed trace of F5 loses the whole body of
// get(key, validPredicate, supplier); with two levels nothing is dropped.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Predicate

class VerifySimpleCacheOrphanLockTraceTest {
    private val created = AtomicInteger()
    private val cache = newSimpleCache()

    @Operation fun get(k: Int): Int {
        return cache.get(k, null as Predicate<Int>?, CountingSupplier(created))
    }
    @Operation fun remove(k: Int): Int? = cache.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(VerifySimpleCacheOrphanLockTraceTest::get, 2)
                        actor(VerifySimpleCacheOrphanLockTraceTest::remove, 2)
                        actor(VerifySimpleCacheOrphanLockTraceTest::get, 2)
                    }
                    thread { actor(VerifySimpleCacheOrphanLockTraceTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

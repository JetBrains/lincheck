// commons-lang3 3.22.0 — AtomicSafeInitializer.get(): "ensures that the initialize() method is called only once".
// Waiting threads spin with parkNanos (AtomicSafeInitializer.java:130-145); a failed initialize() releases the guard
// so that a later get() retries (lines 134-139).
// Two initializers: one whose initialize() always succeeds, one whose first call throws.
// initialize() returns the number of its call, so a second call shows in the results.
// All accesses are AtomicReference get/set/CAS: jmm cannot differ from sc.
import org.apache.commons.lang3.concurrent.AtomicSafeInitializer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CountingSafeInitializer(private val failFirst: Boolean) : AtomicSafeInitializer<Int>() {
    private val calls = AtomicInteger()

    override fun initialize(): Int {
        val n = calls.incrementAndGet()
        if (failFirst && n == 1) throw IllegalStateException("first attempt fails")
        return n
    }
}

private fun callGet(init: AtomicSafeInitializer<Int>): String =
    try { init.get().toString() } catch (e: Exception) { e.javaClass.simpleName }

class AtomicSafeInitializerTest {
    companion object {
        init {
            val warm = CountingSafeInitializer(true)
            callGet(warm); callGet(warm); warm.isInitialized
        }
    }

    private val once = CountingSafeInitializer(failFirst = false)
    private val retry = CountingSafeInitializer(failFirst = true)

    @Operation fun get(): String = callGet(once)
    @Operation fun getRetry(): String = callGet(retry)
    @Operation fun isInitializedRetry(): Boolean = retry.isInitialized

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(AtomicSafeInitializerTest::getRetry) }
                    thread { actor(AtomicSafeInitializerTest::getRetry) }
                }
                post { actor(AtomicSafeInitializerTest::getRetry) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

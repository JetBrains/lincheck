// Verifier's test (aws-sdk-java-v2 utils 2.60.1) for F2: does LruCache.get hand out a value that the same get has
// just closed? The values are AutoCloseable and remember the thread that closed them. get() closes the entry it
// evicted (LruCache.java:79) and returns the value of the entry it looked up (line 80); when the eviction picked the
// entry just added (line 175), both are the same object, closed by the calling thread before the call returns.
// Sequentially this never happens: a get only evicts a less recently used entry, never its own. A value closed by
// *another* thread after the get returned is legitimate eviction and is not flagged.
// Only the classic checker is meant to run (Thread.currentThread() identity).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.cache.lru.LruCache
import java.util.concurrent.atomic.AtomicIntegerArray

class ClosingValue(val name: String) : AutoCloseable {
    @Volatile var closedBy: Thread? = null
    override fun close() {
        closedBy = Thread.currentThread()
    }
}

class VerifyLruCacheClosedValueTest {
    private val calls = AtomicIntegerArray(8)
    private val cache: LruCache<Int, ClosingValue> =
        LruCache.builder<Int, ClosingValue> { k -> ClosingValue("$k#${calls.incrementAndGet(k)}") }.maxSize(1).build()

    @Operation fun get(k: Int): String {
        val v = cache.get(k)
        return if (v.closedBy === Thread.currentThread()) "${v.name} closed by this get" else v.name
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyLruCacheClosedValueTest::get, 2) }
                    thread { actor(VerifyLruCacheClosedValueTest::get, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AwsWarmUp.ensure() }
    }
}

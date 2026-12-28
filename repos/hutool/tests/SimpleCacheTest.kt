// hutool 5.8.48 — cn.hutool.core.lang.SimpleCache: a read/write-locked map plus one ReentrantLock per key for
// get(key, supplier) ("每个key单独获取一把锁", SimpleCache.java:104), with a double check under the key lock
// ("双重检查，防止在竞争锁的过程中已经有其它线程写入", line 108). The supplier returns 1, 2, 3, ... so that every
// creation of a value is visible in the results. Keys 2..3; the map is a HashMap (no weak references).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class SimpleCacheTest {
    private val created = AtomicInteger()
    private val cache = newSimpleCache()

    @Operation fun get(@Param(name = "key") k: Int): Int {
        return cache.get(k, CountingSupplier(created))
    }
    @Operation fun peek(@Param(name = "key") k: Int): Int? = cache.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = cache.remove(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 10
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HutoolWarmUp.ensure() } }
}

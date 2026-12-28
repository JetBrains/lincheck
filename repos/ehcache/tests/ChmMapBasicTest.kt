// Ehcache 3.12.0 — ConcurrentHashMap fork, the plain map operations only (no compute, no removeAllWithHash),
// a lighter random test than ChmMapTest, which timed out under all three checkers.
// The table is created in the constructor (outside the checked execution), so that no scenario races on initTable,
// whose losers spin with Thread.yield (ConcurrentHashMap.java:2314-2316). Default capacity: keys 2..4 in three bins.
import org.ehcache.impl.internal.concurrent.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ChmMapBasicTest {
    private val map = ConcurrentHashMap<Int, Int>().also { it.put(9, 9); it.remove(9) }

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k, v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 800
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { EhcacheWarmUp.ensure() } }
}

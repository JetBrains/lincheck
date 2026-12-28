// Apache Groovy 5.1.4 — org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap (Doug Lea's pre-JSR-133
// "concurrent reader" hash table), checked for linearizability under sequential consistency and the relaxed JMM.
// Writers run under `synchronized (this)`; get() reads the plain field `table` and the plain array slots without a lock
// and only falls back to `synchronized (barrierLock)` when it finds nothing or an invalidated entry.
// Capacity 4 and load factor 0.75 give a threshold of 3: the third insertion rehashes into a table of 8.
import org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Keys from 2 upwards: the checker turns a hash code of 1 into 0 (GUIDE-RUN2.md §6).
@Param(name = "key", gen = IntGen::class, conf = "2:5")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class ConcurrentReaderHashMapTest {
    private val map = ConcurrentReaderHashMap(4)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v) as Int?
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k) as Int?
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k) as Int?
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = map.containsKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            // Two operations before the parallel part make a rehash during the parallel part likely.
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the class once, outside the model checker.
        init {
            val warm = ConcurrentReaderHashMap(4)
            for (k in 2..5) warm.put(k, k)
            check(warm.get(2) == 2 && warm.remove(3) == 3 && !warm.containsKey(3))
        }
    }
}

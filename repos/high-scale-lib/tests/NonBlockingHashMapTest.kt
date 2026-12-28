// high-scale-lib 1.1.4 — NonBlockingHashMap ("identical correctness properties as ConcurrentHashMap"):
// the single-key operations, checked for linearizability. Keys 1, 2 and 3 land in slots 10, 31 and 7 of the
// default 32-pair table (no reprobing, no resize). size() is left out (a striped estimate).
import org.cliffc.high_scale_lib.NonBlockingHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:2")
class NonBlockingHashMapTest {
    private val map = NonBlockingHashMap<Int, Int>()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k, v)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k, v)
    @Operation fun replaceIfEquals(@Param(name = "key") k: Int, @Param(name = "value") o: Int, @Param(name = "value") n: Int): Boolean =
        map.replace(k, o, n)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two removes of the same present key (JCTools #205: both returned the value).
            addCustomScenario {
                initial { actor(NonBlockingHashMapTest::put, 1, 1) }
                parallel {
                    thread { actor(NonBlockingHashMapTest::remove, 1) }
                    thread { actor(NonBlockingHashMapTest::remove, 1) }
                }
                post { actor(NonBlockingHashMapTest::get, 1) }
            }
            // Two puts of the same key (JCTools #319, NonBlockingHashMapLong: put returned the other put's value).
            addCustomScenario {
                parallel {
                    thread { actor(NonBlockingHashMapTest::put, 1, 1) }
                    thread { actor(NonBlockingHashMapTest::put, 1, 2) }
                }
                post { actor(NonBlockingHashMapTest::get, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the map, its CHM and counters (and the static sentinels) outside the model checker.
        init {
            val warm = NonBlockingHashMap<Int, Int>()
            for (i in 1..3) warm.put(i, i)
            check(warm.get(2) == 2 && warm.remove(1) == 1 && warm.putIfAbsent(1, 1) == null && warm.replace(3, 1) == 3)
            check(warm.remove(3, 1) && warm.replace(2, 2, 1))
        }
    }
}

// high-scale-lib 1.1.4 — NonBlockingHashMapLong, the main table (keys 1 and 2, slots 1 and 2 of the 16-slot table).
// Key 0 lives in a separate field and is tested in FindingNbhmlZeroKeyTest. The operations go through the
// ConcurrentMap<Long, V> view (Kotlin cannot pick between the long and Long overloads); they end in the long versions.
import org.cliffc.high_scale_lib.NonBlockingHashMapLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

@Param(name = "key", gen = IntGen::class, conf = "1:2")
@Param(name = "value", gen = IntGen::class, conf = "1:2")
class NonBlockingHashMapLongTest {
    private val map: ConcurrentMap<Long, Int> = NonBlockingHashMapLong<Int>()

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k.toLong(), v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k.toLong())
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k.toLong())
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k.toLong(), v)
    @Operation fun replace(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.replace(k.toLong(), v)
    @Operation fun removeIfEquals(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = map.remove(k.toLong(), v)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Two puts of the same key (JCTools #319: put returned the other put's value).
            addCustomScenario {
                initial { actor(NonBlockingHashMapLongTest::put, 1, 1) }
                parallel {
                    thread { actor(NonBlockingHashMapLongTest::put, 1, 2) }
                    thread { actor(NonBlockingHashMapLongTest::put, 1, 1) }
                }
                post { actor(NonBlockingHashMapLongTest::get, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm: ConcurrentMap<Long, Int> = NonBlockingHashMapLong<Int>()
            warm.put(1L, 1); warm.put(2L, 2)
            check(warm.get(2L) == 2 && warm.remove(1L) == 1 && warm.putIfAbsent(1L, 1) == null && warm.replace(2L, 1) == 2)
            check(warm.remove(2L, 1))
        }
    }
}

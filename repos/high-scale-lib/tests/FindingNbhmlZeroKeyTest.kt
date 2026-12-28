// high-scale-lib 1.1.4 — NonBlockingHashMapLong keeps key 0 in the plain field _val_1 and updates it with one CAS
// whose result is ignored: two putIfAbsent(0, …) can both return null (stephenc/high-scale-lib#5, JCTools #434).
import org.cliffc.high_scale_lib.NonBlockingHashMapLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingNbhmlZeroKeyTest {
    private val map: ConcurrentMap<Long, Int> = NonBlockingHashMapLong<Int>()

    @Operation fun putIfAbsent(v: Int): Int? = map.putIfAbsent(0L, v)
    @Operation fun get(): Int? = map.get(0L)

    // Two threads put-if-absent key 0 into an empty map.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingNbhmlZeroKeyTest::putIfAbsent, 1) }
                    thread { actor(FindingNbhmlZeroKeyTest::putIfAbsent, 2) }
                }
                post { actor(FindingNbhmlZeroKeyTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm: ConcurrentMap<Long, Int> = NonBlockingHashMapLong<Int>()
            check(warm.putIfAbsent(0L, 1) == null && warm.putIfAbsent(0L, 2) == 1 && warm.get(0L) == 1)
        }
    }
}

// JDK 17 — ConcurrentSkipListMap: a remove of an absent key runs while another thread inserts a different key.
// The remover reaches the fresh node through a plain read of its predecessor's next field; if it then reads
// the default value (null) of the node's plain val field, it treats the live node as deleted and unlinks it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentSkipListMap

class FindingSkipListFreshNodeTest {
    private val map = ConcurrentSkipListMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSkipListFreshNodeTest::put, 2, 2) }
                    thread { actor(FindingSkipListFreshNodeTest::remove, 1) }
                }
                post { actor(FindingSkipListFreshNodeTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

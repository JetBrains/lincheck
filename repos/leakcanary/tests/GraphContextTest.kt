// LeakCanary main @7534888 (unreleased) — shark.GraphContext, the per-graph store that "several threads reading from
// the same HeapGraph can share" (GraphContext.kt:12-14). Backed by a ConcurrentHashMap; getOrPut computes outside any
// lock and settles races with putIfAbsent: "The value that made it into the store first then wins and is returned
// to all callers" (lines 29-30); compute is atomic (lines 49-62); a null value and a missing key are the same thing
// (lines 9-10). Check-then-act on a concurrent map (GUIDE-RUN3 §2, category c).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import shark.GraphContext

@Param(name = "key", gen = IntGen::class, conf = "0:1")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class GraphContextTest {
    private val context = GraphContext()
    private val keys = arrayOf("a", "b")

    @Operation fun getOrPut(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int =
        context.getOrPut(keys[k]) { v }

    @Operation fun getOrPutNull(@Param(name = "key") k: Int): Int? = context.getOrPut<Int?>(keys[k]) { null }
    @Operation fun get(@Param(name = "key") k: Int): Int? = context[keys[k]]
    @Operation fun set(@Param(name = "key") k: Int, @Param(name = "value") v: Int) { context[keys[k]] = v }
    @Operation fun setNull(@Param(name = "key") k: Int) { context[keys[k]] = null as Int? }
    @Operation fun increment(@Param(name = "key") k: Int): Int? = context.compute<Int>(keys[k]) { (it ?: 0) + 1 }
    @Operation fun contains(@Param(name = "key") k: Int): Boolean = keys[k] in context
    @Operation fun remove(@Param(name = "key") k: Int) { context -= keys[k] }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The documented race: two getOrPut of the same key with different values; both must return one value.
            addCustomScenario {
                parallel {
                    thread { actor(GraphContextTest::getOrPut, 0, 2) }
                    thread { actor(GraphContextTest::getOrPut, 0, 3) }
                }
                post { actor(GraphContextTest::get, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Verifier's check of why the first run missed the double clear (run2/VERIFY.md, R1): the first run's
// "clear-vs-put" part of TrieMapTest, unchanged (same map, operations, scenario and warm-up), with the cap raised
// from 500 to 20,000 executions. Key 2 is absent at the start, so put(2, 2) returns null in both orders; the double
// clear is visible only if T2's size() also runs between the two effective clears (size 1, final snapshot 0).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import scala.collection.concurrent.TrieMap

class VerifyFirstRunClearVsPutTest {
    private val map = TrieMap<Int, Int>(CollidingAtRootHashing(), scala.math.Equiv.universal<Int>())

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v).toNullable()
    @Operation fun get(k: Int): Int? = map.get(k).toNullable()
    @Operation fun size(): Int = map.size()
    @Operation fun clear() { map.clear() }

    /** As in TrieMapTest: 10 * value(1) + value(2) read from one read-only snapshot, 0 for an absent key. */
    @Operation fun snapshot(): Int {
        val view = map.readOnlySnapshot() as TrieMap<Int, Int>
        return 10 * (view.get(1).toNullable() ?: 0) + (view.get(2).toNullable() ?: 0)
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(VerifyFirstRunClearVsPutTest::put, 1, 1) }
                parallel {
                    thread { actor(VerifyFirstRunClearVsPutTest::clear); actor(VerifyFirstRunClearVsPutTest::get, 2) }
                    thread { actor(VerifyFirstRunClearVsPutTest::put, 2, 2); actor(VerifyFirstRunClearVsPutTest::size) }
                }
                post { actor(VerifyFirstRunClearVsPutTest::snapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ScalaWarmUp.ensure() } }
}

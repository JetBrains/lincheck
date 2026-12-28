// Verifier's cross-check of F2 against scala-library 2.13.18: the scenario of FindingClearTwiceTest, run on
// scala.collection.concurrent.TrieMap. Scala's RDCSS_ROOT (TrieMap.scala:787-793) also reads desc.committed after
// RDCSS_Complete, and a helping thread writes it only after its CAS_ROOT(desc, nv) (TrieMap.scala:774-775);
// clear() retries on false (TrieMap.scala:881-884).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import scala.collection.concurrent.TrieMap

private fun <T> scala.Option<T>.orNullForVerify(): T? = if (isEmpty()) null else get()

class VerifyScalaTrieMapDoubleClearTest {
    private val map = TrieMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v).orNullForVerify()
    @Operation fun get(k: Int): Int? = map.get(k).orNullForVerify()
    @Operation fun clear() { map.clear() }

    // put(2, 3) returns null only if the clear came first; then the map must end with 2 -> 3.
    // If the put came first, it returns 1 and the map ends empty.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(VerifyScalaTrieMapDoubleClearTest::put, 2, 1) }
                parallel {
                    thread { actor(VerifyScalaTrieMapDoubleClearTest::clear) }
                    thread { actor(VerifyScalaTrieMapDoubleClearTest::put, 2, 3) }
                }
                post { actor(VerifyScalaTrieMapDoubleClearTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ScalaTrieMapWarmUp.ensure() } }
}

/** Initialises the Scala collection classes on the plain JVM, outside the model checker. */
object ScalaTrieMapWarmUp {
    init {
        try {
            val m = TrieMap<Int, Int>()
            m.put(2, 1); m.get(2); m.clear(); m.put(2, 3); m.get(2); m.readOnlySnapshot(); m.size()
        } catch (e: Throwable) {
            println("HUNT_NOTE scala warm-up failed: $e")
        }
    }

    fun ensure() {}
}

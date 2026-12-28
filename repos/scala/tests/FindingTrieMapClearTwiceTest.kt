// scala-library 2.13.18 — scala.collection.concurrent.TrieMap: clear() can take effect twice, so a put that
// completed between the two effective clears is erased.
//
// clear() (TrieMap.scala:881-884) retries while RDCSS_ROOT returns false. RDCSS_ROOT (787-793) installs its
// descriptor and returns desc.committed (791), but a helping thread that finds the descriptor in RDCSS_READ_ROOT
// (753-760) swaps the root itself (774) and only then writes desc.committed = true (775). If the owner reads
// committed in between, it reports a committed clear as failed and clears again.
//
// Initial {2 -> 10}; clear() || put(2, 20); then get(2). Linearizable outcomes:
//   clear; put(2, 20)  ->  put = null, get = 20
//   put(2, 20); clear  ->  put = 10,   get = null
// The bug gives put = null and get = null.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import scala.collection.concurrent.TrieMap

private fun <T> scala.Option<T>.orNullForClearTwice(): T? = if (isEmpty()) null else get()

class FindingTrieMapClearTwiceTest {
    private val map = TrieMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v).orNullForClearTwice()
    @Operation fun get(k: Int): Int? = map.get(k).orNullForClearTwice()
    @Operation fun clear() { map.clear() }

    // Key 2 (not 1: Lincheck turns a hashCode() of 1 into 0 for objects created in the run).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingTrieMapClearTwiceTest::put, 2, 10) }
                parallel {
                    thread { actor(FindingTrieMapClearTwiceTest::clear) }
                    thread { actor(FindingTrieMapClearTwiceTest::put, 2, 20) }
                }
                post { actor(FindingTrieMapClearTwiceTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TrieMapClearTwiceWarmUp.ensure() } }
}

/** Initialises the Scala collection classes on the plain JVM, before the model checker starts. */
object TrieMapClearTwiceWarmUp {
    init {
        try {
            val m = TrieMap<Int, Int>()
            m.put(2, 10); m.get(2); m.clear(); m.put(2, 20); m.get(2)
        } catch (e: Throwable) {
            println("HUNT_NOTE scala warm-up failed: $e")
        }
    }

    fun ensure() {}
}

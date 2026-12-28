// Verifier, h2 2.5.252 — the remove side of F1 under `classic`: a remove(2) that read the segment before a concurrent
// put replaced it by a resized copy runs on the discarded segment (resizeIfNeeded returns the stale segment,
// CacheLongKeyLIRS.java:177-183), returns 2, and key 2 stays readable in the live segment.
// Only peek(2) is checked afterwards, so a lost put (the other direction) does not fail this test.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyLirsResizeLostRemoveTest {
    private val cache = lirsCache(1L shl 20).apply { for (k in 2L..8L) put(k, k.toInt()) }

    @Operation fun put(k: Int, v: Int): Int? = cache.put(k.toLong(), v)
    @Operation fun remove(k: Int): Int? = cache.remove(k.toLong())
    @Operation fun peek(k: Int): Int? = cache.peek(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyLirsResizeLostRemoveTest::put, 10, 10) }
                    thread { actor(VerifyLirsResizeLostRemoveTest::remove, 2) }
                }
                post { actor(VerifyLirsResizeLostRemoveTest::peek, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

// Verifier, h2 2.5.252 — the overwrite side of F1 under `classic`: a put(2, 20) that read the segment before a
// concurrent put replaced it by a resized copy writes into the discarded segment (CacheLongKeyLIRS.java:177-183),
// returns the old value 2, and the live segment keeps 2: the replaced value stays readable.
// Only peek(2) is checked afterwards, so losing the insert of key 10 (the other direction) does not fail this test.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class VerifyLirsResizeStaleOverwriteTest {
    private val cache = lirsCache(1L shl 20).apply { for (k in 2L..8L) put(k, k.toInt()) }

    @Operation fun put(k: Int, v: Int): Int? = cache.put(k.toLong(), v)
    @Operation fun peek(k: Int): Int? = cache.peek(k.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyLirsResizeStaleOverwriteTest::put, 2, 20) }
                    thread { actor(VerifyLirsResizeStaleOverwriteTest::put, 10, 10) }
                }
                post { actor(VerifyLirsResizeStaleOverwriteTest::peek, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

// h2 2.5.252 — CacheLongKeyLIRS: a put or remove that read the segment before a concurrent writer replaced it by a
// resized copy is applied to the discarded segment (resizeIfNeeded returns the stale segment, CacheLongKeyLIRS.java:
// 170-184), so the update is lost.
// One segment with plenty of memory; 7 entries fill the initial 8-bucket table above 75% (getNewMapLen, line 696),
// so the next put or remove resizes the segment before it writes.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLirsResizeLostUpdateTest {
    private val cache = lirsCache(1L shl 20).apply { for (k in 2L..8L) put(k, k.toInt()) }

    @Operation fun put(k: Int, v: Int): Int? = cache.put(k.toLong(), v)
    @Operation fun remove(k: Int): Int? = cache.remove(k.toLong())
    @Operation fun peek(k: Int): Int? = cache.peek(k.toLong())

    // Keys 2..8 cached; one thread adds key 10 while the other removes key 2; afterwards both keys are looked up.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLirsResizeLostUpdateTest::put, 10, 10) }
                    thread { actor(FindingLirsResizeLostUpdateTest::remove, 2) }
                }
                post { actor(FindingLirsResizeLostUpdateTest::peek, 10); actor(FindingLirsResizeLostUpdateTest::peek, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

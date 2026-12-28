// h2 2.5.252 — CacheLongKeyLIRS: peek() of a non-resident entry throws NullPointerException while a concurrent get()
// makes the entry resident again. Entry.getValue() (CacheLongKeyLIRS.java:1182) reads `value` and then `reference`
// without the segment lock; access() (lines 761-763) stores `value = v` and then `reference = null`.
// One segment with room for two entries: put(4) turns the oldest entry, key 2, into a non-resident entry whose value
// is held by a WeakReference (the Integer cache keeps the value 2 alive, so it is never cleared).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLirsPeekPromoteNpeTest {
    private val cache = lirsCache(256).apply { put(2L, 2); put(3L, 3); put(4L, 4) }

    @Operation fun peek(k: Int): Int? = cache.peek(k.toLong())
    @Operation fun get(k: Int): Int? = cache.get(k.toLong())

    // Key 2 is non-resident; one thread peeks it while the other gets it (which makes it resident and hot).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLirsPeekPromoteNpeTest::peek, 2) }
                    thread { actor(FindingLirsPeekPromoteNpeTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

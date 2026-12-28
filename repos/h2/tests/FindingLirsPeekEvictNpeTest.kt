// h2 2.5.252 — CacheLongKeyLIRS: peek() of a resident entry throws NullPointerException while a concurrent put()
// evicts that entry. evictBlock() (CacheLongKeyLIRS.java:909-910) stores `reference = new WeakReference(value)` and
// then `value = null` with plain stores under the segment lock; Entry.getValue() (line 1182) reads `value` and then
// `reference` with plain loads and no lock. Under sequential consistency a reader that sees value == null also sees
// the reference; under the JMM it can see the new null value and the old (default) null reference.
// One segment with room for two entries: put(4) evicts the oldest entry, key 2.
// peek() may return 2 or null here: the Javadoc allows null once the entry is non-resident ("@return the value, or
// null if there is no resident entry"), and Entry.getValue() reads `value` twice, so a plain interleaving already
// returns null (first version of this test, WRONG-TEST). The operation therefore only reports whether peek() threw.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLirsPeekEvictNpeTest {
    private val cache = lirsCache(256).apply { put(2L, 2); put(3L, 3) }

    @Operation fun peek(k: Int): Boolean { cache.peek(k.toLong()); return true }
    @Operation fun put(k: Int, v: Int): Int? = cache.put(k.toLong(), v)

    // Keys 2 and 3 cached (the cache is full); one thread peeks key 2 while the other adds key 4.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLirsPeekEvictNpeTest::peek, 2) }
                    thread { actor(FindingLirsPeekEvictNpeTest::put, 4, 4) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

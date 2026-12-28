// h2 2.5.252 — CacheLongKeyLIRS: peek() of a key that a concurrent put() is adding throws NullPointerException under
// the JMM. Segment.put() builds `new Entry(key, value, memory)` (CacheLongKeyLIRS.java:811; the constructor stores
// the non-final field `value`, line 1161) and publishes it with plain stores (lines 813-814); peek() finds it with
// plain loads (lines 976-978) and Entry.getValue() (line 1182) can read the allocation defaults of `value` and
// `reference`. Only the final fields `key` and `memory` are covered by the final-field guarantee of JLS 17.5.
// The operation only reports whether peek() threw: a null or 2 result is fine (the put may not have happened yet).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLirsPeekNewEntryNpeTest {
    private val cache = lirsCache(1L shl 20)

    @Operation fun peek(k: Int): Boolean { cache.peek(k.toLong()); return true }
    @Operation fun put(k: Int, v: Int): Int? = cache.put(k.toLong(), v)

    // An empty cache; one thread adds key 2 while the other peeks it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLirsPeekNewEntryNpeTest::put, 2, 2) }
                    thread { actor(FindingLirsPeekNewEntryNpeTest::peek, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { H2WarmUp.ensure() } }
}

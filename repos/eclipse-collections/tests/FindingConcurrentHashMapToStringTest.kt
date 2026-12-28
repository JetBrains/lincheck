// Eclipse Collections 13.0.0 — org.eclipse.collections.impl.map.mutable.ConcurrentHashMap.toString()
// (ConcurrentHashMap.java:1380-1404) checks isEmpty() (the size counter) and then calls iterator.next()
// without hasNext(): when the map is emptied in between, or when a put() has already counted its entry
// but not yet linked it, next() throws NoSuchElementException.
//
// With a single key the only sequential answers of toString() are "{1=1}" and "{}".
import org.eclipse.collections.impl.map.mutable.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingConcurrentHashMapToStringTest {
    // initial capacity 4 -> 8 buckets: keeps the iterator's scan short
    private val map = ConcurrentHashMap<Int, Int>(4)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun mapToString(): String = map.toString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
        }
    }
        // The only entry is removed while toString() runs.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(FindingConcurrentHashMapToStringTest::put, 1, 1) }
                    parallel {
                        thread { actor(FindingConcurrentHashMapToStringTest::mapToString) }
                        thread { actor(FindingConcurrentHashMapToStringTest::remove, 1) }
                    }
                }
            }
        }
        // The first entry is inserted while toString() runs (put() increments the size before its CAS).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(FindingConcurrentHashMapToStringTest::mapToString) }
                        thread { actor(FindingConcurrentHashMapToStringTest::put, 1, 1) }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Apache Groovy 5.1.4 — ConcurrentReaderHashMap.putAll(m) copies nothing when m is smaller than the rehash threshold:
// the copy loop sits inside `while (n >= threshold) { ... }` (ConcurrentReaderHashMap.java:774-783).
// A sequential defect, so the test needs an explicit specification: the class itself, run sequentially, would agree
// with itself. The specification is java.util.HashMap with the same two operations.
import org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingReaderMapPutAllTest {
    private val map = ConcurrentReaderHashMap()

    @Operation fun putAll(a: Int, b: Int) = map.putAll(linkedMapOf(a to a, b to b))
    @Operation fun get(k: Int): Int? = map.get(k) as Int?

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            sequentialSpecification = HashMapSpec::class.java
            addCustomScenario {
                initial { actor(FindingReaderMapPutAllTest::putAll, 2, 3) }
                parallel {
                    thread { actor(FindingReaderMapPutAllTest::get, 2) }
                    thread { actor(FindingReaderMapPutAllTest::get, 3) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** The `java.util.Map` contract of the two operations. */
class HashMapSpec {
    private val m = HashMap<Int, Int>()
    fun putAll(a: Int, b: Int) = m.putAll(linkedMapOf(a to a, b to b))
    fun get(k: Int): Int? = m[k]
}

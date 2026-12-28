// Verifier's re-check of F2 without any concurrency: ConcurrentReaderHashMap.putAll(m) copies nothing when m is
// smaller than the resize threshold, and the copy constructor builds an empty map.
// `plain` runs on the JUnit thread with no Lincheck at all; `classic` is a Lincheck scenario with a single thread
// against java.util.HashMap (HashMapSpec, declared in FindingReaderMapPutAllTest.kt).
import org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class VerifyReaderMapPutAllSequentialTest {
    private val map = ConcurrentReaderHashMap()

    @Operation fun putAll(a: Int, b: Int) = map.putAll(linkedMapOf(a to a, b to b))
    @Operation fun get(k: Int): Int? = map.get(k) as Int?

    @Test fun plain() {
        // A new map: 32 slots, threshold 24.
        val small = ConcurrentReaderHashMap()
        small.putAll(linkedMapOf(2 to 2, 3 to 3))
        val g2 = small.get(2)
        val g3 = small.get(3)
        val size = small.size
        val copy = ConcurrentReaderHashMap(linkedMapOf(2 to 2, 3 to 3))
        val copySize = copy.size
        val copyGet = copy.get(2)
        // Control: capacity 4 (threshold 3) and 3 mappings, so `n >= threshold` holds and the loop body runs.
        val big = ConcurrentReaderHashMap(4)
        big.putAll(linkedMapOf(2 to 2, 3 to 3, 4 to 4))
        val bigSize = big.size
        val bigGet = big.get(2)
        val ref = HashMap<Any?, Any?>(linkedMapOf(2 to 2, 3 to 3))
        println("VERIFY putAll({2=2, 3=3}) into a new map: get(2)=$g2 get(3)=$g3 size=$size; java.util.HashMap: size=${ref.size} get(2)=${ref[2]}")
        println("VERIFY new ConcurrentReaderHashMap({2=2, 3=3}): size=$copySize get(2)=$copyGet")
        println("VERIFY control, putAll of 3 mappings into capacity 4 (threshold 3): size=$bigSize get(2)=$bigGet")
        check(g2 == 2 && g3 == 3 && size == 2 && copySize == 2) { "putAll and the copy constructor lost the mappings" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            sequentialSpecification = HashMapSpec::class.java
            addCustomScenario {
                parallel {
                    thread {
                        actor(VerifyReaderMapPutAllSequentialTest::putAll, 2, 3)
                        actor(VerifyReaderMapPutAllSequentialTest::get, 2)
                        actor(VerifyReaderMapPutAllSequentialTest::get, 3)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
}

// Verifier's test for F4 (SPEC-ONLY, JDK code). Two threads call keySet() on the same fresh view of a
// CopyOnWriteMap.Tree, i.e. JDK 21 Collections.UnmodifiableMap.keySet():
//   if (keySet==null) keySet = unmodifiableSet(m.keySet()); return keySet;   (Collections.java:1677-1679)
// Two plain reads of the lazily set field; under the checker's relaxed model the second can go back to null (CoRR).
import hudson.util.CopyOnWriteMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCopyOnWriteMapKeySetNullTest {
    private val map = CopyOnWriteMap.Tree<Int, Int>()

    @Operation fun keys(): String = map.keys.toString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCopyOnWriteMapKeySetNullTest::keys) }
                    thread { actor(FindingCopyOnWriteMapKeySetNullTest::keys) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            check(FindingCopyOnWriteMapKeySetNullTest().keys() == "[]")
        }
    }
}

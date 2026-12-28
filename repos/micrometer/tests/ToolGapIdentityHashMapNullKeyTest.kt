// Lincheck tool gap (verifier's reproducer, no Micrometer code): a scenario that uses a null key of a
// java.util.IdentityHashMap makes IdentityHashMap.maskNull read the static sentinel IdentityHashMap.NULL_KEY.
// Lincheck's SnapshotTracker records that static field read and keeps its value, NULL_KEY itself, as a key of its own
// IdentityHashMap (trackedObjects), where the sentinel stands for the null key. At the end of the first invocation
// SnapshotTracker.restoreValues() iterates those keys, gets null back and fails Kotlin's null check
// (NullPointerException at SnapshotTracker.kt:118) under every checker.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.IdentityHashMap

class ToolGapIdentityHashMapNullKeyTest {
    private val map = IdentityHashMap<Any?, Int>()

    @Operation fun putNull(v: Int): Int? = map.put(null, v)
    @Operation fun getNull(): Int? = map.get(null)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapIdentityHashMapNullKeyTest::putNull, 2) }
                    thread { actor(ToolGapIdentityHashMapNullKeyTest::getNull) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

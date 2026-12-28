// jadx 1.5.6 (jadx-core) — ClassInfo.fromType hands out two different ClassInfo instances for one class type.
// Two threads look up a type that is not cached yet; both miss, both build an instance, and InfoStorage.putCls
// returns the first instance to the second thread but stores the second one (HashMap.put, not putIfAbsent).
import jadx.api.JadxArgs
import jadx.core.dex.info.ClassInfo
import jadx.core.dex.nodes.RootNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingClassInfoDuplicateTest {
    @Suppress("DEPRECATION")
    private val root = RootNode(JadxArgs())

    /** Two lookups of the same class type: true if both return the same instance. */
    @Operation fun same(c: Int): Boolean {
        val a = ClassInfo.fromName(root, clsName(c))
        val b = ClassInfo.fromName(root, clsName(c))
        return a === b
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingClassInfoDuplicateTest::same, 2) }
                    thread { actor(FindingClassInfoDuplicateTest::same, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// jadx 1.5.6 (jadx-core) — relaxed-memory check of ClassInfo.fromType: the lookup InfoStorage.getCls reads the
// HashMap without the lock, so a ClassInfo built and registered by another thread reaches it without a
// happens-before edge. Under sequential consistency both threads always see the full name "C2".
import jadx.api.JadxArgs
import jadx.core.dex.info.ClassInfo
import jadx.core.dex.nodes.RootNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ClassInfoPublishTest {
    @Suppress("DEPRECATION")
    private val root = RootNode(JadxArgs())

    /** Full name of the instance the cache hands out. */
    @Operation fun name(c: Int): String? = ClassInfo.fromName(root, clsName(c)).fullName

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ClassInfoPublishTest::name, 2) }
                    thread { actor(ClassInfoPublishTest::name, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

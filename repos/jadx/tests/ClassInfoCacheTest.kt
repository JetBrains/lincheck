// jadx 1.5.6 (jadx-core) — ClassInfo.fromType and its InfoStorage: the cache that keeps one ClassInfo per class type.
// fromType reads the HashMap without the lock (InfoStorage.getCls) and, on a miss, builds a ClassInfo and registers
// it with the synchronized putCls, which returns the instance registered first.
import jadx.api.JadxArgs
import jadx.core.dex.info.ClassInfo
import jadx.core.dex.nodes.RootNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "cls", gen = IntGen::class, conf = "2:3")
class ClassInfoCacheTest {
    @Suppress("DEPRECATION")
    private val root = RootNode(JadxArgs())

    /** Two lookups of the same class type: the cache must hand out the same instance both times. */
    @Operation fun same(@Param(name = "cls") c: Int): Boolean {
        val a = ClassInfo.fromName(root, clsName(c))
        val b = ClassInfo.fromName(root, clsName(c))
        return a === b
    }

    /** Full name of the cached instance: a reader must never see a half-built ClassInfo. */
    @Operation fun name(@Param(name = "cls") c: Int): String? = ClassInfo.fromName(root, clsName(c)).fullName

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// jadx 1.5.6 (jadx-core) — relaxed-memory check of AttributeStorage: the first attribute of a storage makes
// writeAttributes publish a new IdentityHashMap through the plain field `attributes` (under the storage's monitor),
// while readers (contains/get) read the field and the map without a lock.
// The node already has a flag, so its storage exists and no lazy-initialisation race is involved: under sequential
// consistency has(3) returns true or false and never fails.
import jadx.api.plugins.input.data.attributes.IJadxAttrType
import jadx.core.dex.attributes.AFlag
import jadx.core.dex.instructions.InsnType
import jadx.core.dex.nodes.InsnNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AttributeStoragePublishTest {
    private val node = InsnNode(InsnType.NOP, 0).apply { add(AFlag.SYNTHETIC) }
    private val type3: IJadxAttrType<TestAttr> = IJadxAttrType.create()

    @Operation fun add() = node.addAttr(TestAttr(type3))
    @Operation fun has(): Boolean = node.contains(type3)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(AttributeStoragePublishTest::add) }
                    thread { actor(AttributeStoragePublishTest::has) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

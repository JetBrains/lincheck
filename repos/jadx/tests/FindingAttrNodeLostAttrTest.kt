// jadx 1.5.6 (jadx-core) — two attributes added at the same time to a node without attributes: one is lost.
// Both threads see the shared empty storage in AttrNode.initStorage, both create a new AttributeStorage and both
// store it in the plain field `storage`; the attribute added to the overwritten storage disappears.
import jadx.api.plugins.input.data.attributes.IJadxAttrType
import jadx.core.dex.instructions.InsnType
import jadx.core.dex.nodes.InsnNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAttrNodeLostAttrTest {
    private val node = InsnNode(InsnType.NOP, 0)
    private val type2: IJadxAttrType<TestAttr> = IJadxAttrType.create()
    private val type3: IJadxAttrType<TestAttr> = IJadxAttrType.create()
    private fun type(a: Int) = if (a == 2) type2 else type3

    @Operation fun add(a: Int) = node.addAttr(TestAttr(type(a)))
    @Operation fun has(a: Int): Boolean = node.contains(type(a))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAttrNodeLostAttrTest::add, 2) }
                    thread { actor(FindingAttrNodeLostAttrTest::add, 3) }
                }
                post {
                    actor(FindingAttrNodeLostAttrTest::has, 2)
                    actor(FindingAttrNodeLostAttrTest::has, 3)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

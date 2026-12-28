// jadx 1.5.6 (jadx-core) — removing the last attribute of a node loses an attribute that another thread adds.
// remove() empties the storage and AttrNode.unloadIfEmpty checks storage.isEmpty() and then replaces the storage by
// the shared empty one; an attribute added to the old storage between the check and the store disappears.
import jadx.api.plugins.input.data.attributes.IJadxAttrType
import jadx.core.dex.instructions.InsnType
import jadx.core.dex.nodes.InsnNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAttrNodeUnloadIfEmptyTest {
    private val node = InsnNode(InsnType.NOP, 0)
    private val type2: IJadxAttrType<TestAttr> = IJadxAttrType.create()
    private val type3: IJadxAttrType<TestAttr> = IJadxAttrType.create()
    private fun type(a: Int) = if (a == 2) type2 else type3

    @Operation fun add(a: Int) = node.addAttr(TestAttr(type(a)))
    @Operation fun remove(a: Int) = node.remove(type(a))
    @Operation fun has(a: Int): Boolean = node.contains(type(a))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingAttrNodeUnloadIfEmptyTest::add, 2) }
                parallel {
                    thread { actor(FindingAttrNodeUnloadIfEmptyTest::remove, 2) }
                    thread { actor(FindingAttrNodeUnloadIfEmptyTest::add, 3) }
                }
                post { actor(FindingAttrNodeUnloadIfEmptyTest::has, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

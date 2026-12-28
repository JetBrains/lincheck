// jadx 1.5.6 (jadx-core) — AttrNode with its AttributeStorage: the attribute store of every jadx node (classes,
// methods, fields, instructions). Attribute map writes are synchronized (AttributeStorage.writeAttributes, added for
// the crash of issue #2001: a background unload racing with attribute writes); AttrNode creates the storage lazily
// (initStorage) and drops it again when it becomes empty (unloadIfEmpty), both without a lock.
// InsnNode is the node class with the least setup; it inherits the attribute methods from AttrNode unchanged.
import jadx.api.plugins.input.data.attributes.IJadxAttrType
import jadx.core.dex.instructions.InsnType
import jadx.core.dex.nodes.InsnNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "attr", gen = IntGen::class, conf = "2:3")
class AttrNodeTest {
    private val node = InsnNode(InsnType.NOP, 0)
    private val type2: IJadxAttrType<TestAttr> = IJadxAttrType.create()
    private val type3: IJadxAttrType<TestAttr> = IJadxAttrType.create()
    private fun type(a: Int) = if (a == 2) type2 else type3

    @Operation fun add(@Param(name = "attr") a: Int) = node.addAttr(TestAttr(type(a)))
    @Operation fun remove(@Param(name = "attr") a: Int) = node.remove(type(a))
    @Operation fun has(@Param(name = "attr") a: Int): Boolean = node.contains(type(a))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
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

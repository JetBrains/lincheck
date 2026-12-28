// Jenkins core 2.594 — hudson.util.CopyOnWriteList: "List-like implementation that has copy-on-write semantics.
// This class is suitable where highly concurrent access is needed, yet the write operation is relatively uncommon"
// (CopyOnWriteList.java:46-50). add/addAll/remove are synchronized copy-and-swap updates of the volatile `core`;
// clear() and replaceBy() write `core` without the lock (lines 124-144). PersistedList, DescribableList and
// Jenkins' clouds list are built on it.
import hudson.util.CopyOnWriteList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Collections

@Param(name = "x", gen = IntGen::class, conf = "2:3")
class CopyOnWriteListTest {
    private val list = CopyOnWriteList<Int>()

    @Operation fun add(@Param(name = "x") x: Int) = list.add(x)
    @Operation fun remove(@Param(name = "x") x: Int): Boolean = list.remove(x)
    @Operation fun clear() = list.clear()
    @Operation fun replaceBy(@Param(name = "x") x: Int) = list.replaceBy(Collections.singletonList(x))
    @Operation fun snapshot(): String = list.toString()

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

    companion object {
        init {
            val t = CopyOnWriteListTest()
            t.add(2); t.add(3); t.remove(2); t.replaceBy(3); t.clear(); t.add(2)
            check(t.snapshot() == "[2]")
        }
    }
}

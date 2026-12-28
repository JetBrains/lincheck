// Jenkins core 2.594 — hudson.util.CopyOnWriteList: clear() is not synchronized, so an add() that copied the old
// list before the clear() writes the old elements back after it (CopyOnWriteList.java:69-73 against 142-144).
import hudson.util.CopyOnWriteList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCopyOnWriteListClearTest {
    private val list = CopyOnWriteList<Int>()

    @Operation fun add(x: Int) = list.add(x)
    @Operation fun clear() = list.clear()
    @Operation fun snapshot(): String = list.toString()

    // The list holds 2; add(3) races with clear(); then the list is read.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCopyOnWriteListClearTest::add, 2) }
                parallel {
                    thread { actor(FindingCopyOnWriteListClearTest::add, 3) }
                    thread { actor(FindingCopyOnWriteListClearTest::clear) }
                }
                post { actor(FindingCopyOnWriteListClearTest::snapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val t = FindingCopyOnWriteListClearTest()
            t.add(2); t.clear(); t.add(3)
            check(t.snapshot() == "[3]")
        }
    }
}

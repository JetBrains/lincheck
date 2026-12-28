// LSPosed @df74d83e — de.robv.android.xposed.XposedBridge.CopyOnWriteSortedSet (core, XposedBridge.java:334-384):
// the copy-on-write set that keeps the callbacks of a hooked layout (XResources.hookLayout/unhookLayout, read by
// getLayout through getSnapshot). Writers (add, remove, clear) hold the set's monitor and publish a new sorted array
// through a volatile field; readers take that array without a lock. Checked for linearizability.
import de.robv.android.xposed.XposedBridge
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "e", gen = IntGen::class, conf = "2:4")
class CopyOnWriteSortedSetTest {
    private val set = XposedBridge.CopyOnWriteSortedSet<Int>()

    @Operation fun add(@Param(name = "e") e: Int): Boolean = set.add(e)
    @Operation fun remove(@Param(name = "e") e: Int): Boolean = set.remove(e)
    @Operation fun clear() = set.clear()

    /** `getSnapshot()`: the published array, as a string. */
    @Operation fun snapshot(): String = render(set.snapshot)

    /** `getSnapshot(T[])`: the copy that LayoutInflatedParam takes (XC_LayoutInflated.java:59), as a string. */
    @Operation fun snapshotCopy(): String = render(set.getSnapshot(arrayOfNulls<Int>(0)))

    private fun render(a: Array<out Any?>): String {
        val sb = StringBuilder()
        for (x in a) sb.append(x).append(',')
        return sb.toString()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 1
            addCustomScenario {
                initial { actor(CopyOnWriteSortedSetTest::add, 3) }
                parallel {
                    thread { actor(CopyOnWriteSortedSetTest::add, 2); actor(CopyOnWriteSortedSetTest::remove, 3) }
                    thread { actor(CopyOnWriteSortedSetTest::snapshot); actor(CopyOnWriteSortedSetTest::snapshotCopy) }
                }
                post { actor(CopyOnWriteSortedSetTest::snapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// xodus-utils 2.0.1 — PersistentHashMap updated by concurrent writers through the library's optimistic retry loop
// `writeFinally` (PersistentEx.kt: `while (!write(block)) {}`, where `write` = beginWrite, block, endWrite).
// endWrite() is documented as "Try to merge changes into the base tree. @return true if merging succeeded"
// (PersistentHashSet.java:114-118); the upstream competingWritesTest expects the second of two writers that began
// from the same root to get `false`. Readers use getCurrent(), an immutable snapshot.
// Caveat found after the run: Lincheck turns hashCode() == 1 of an object created in the test into 0, which breaks
// key 1 here (RESULT.md, "Tool gaps"); the failure this class reported uses key 2 only and is a real interleaving.
import jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap
import jetbrains.exodus.core.dataStructures.persistent.writeFinally
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class PersistentHashMapWritersTest {
    private val map = PersistentHashMap<Int, Int>()

    @Operation
    fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int) = map.writeFinally { this.put(k, v) }

    @Operation
    fun remove(@Param(name = "key") k: Int): Int? {
        var removed: Int? = null
        map.writeFinally { removed = this.removeKey(k) }
        return removed
    }

    @Operation
    fun get(@Param(name = "key") k: Int): Int? = map.current.get(k)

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

    companion object { init { XodusWarmUp.ensure() } }
}

// xodus-utils 2.0.1 — PersistentBitTreeLongSet: one writer commits with beginWrite()/endWrite(),
// other threads read immutable snapshots with beginRead(). A snapshot must be consistent: its size() equals
// the number of keys it contains (the upstream PersistentHashSetTest.testSizeAtomicity checks the same property
// for the hash set with one writer thread and one reader thread).
// The set keeps its size in a plain field next to the tree root and writes it after publishing the new root
// (PersistentBitTreeLongSet.kt:189-195, "TODO: consistent size update").
import jetbrains.exodus.core.dataStructures.persistent.PersistentBitTreeLongSet
import jetbrains.exodus.core.dataStructures.persistent.read
import jetbrains.exodus.core.dataStructures.persistent.write
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
class PersistentBitTreeLongSetTest {
    private val set = PersistentBitTreeLongSet()

    // Single writer: all writes run in one thread, as in the library's own callers (BlockSet under the log's lock).
    @Operation(nonParallelGroup = "writer")
    fun add(@Param(name = "key") k: Int): Boolean = set.write { this.add(k.toLong()) }

    @Operation(nonParallelGroup = "writer")
    fun remove(@Param(name = "key") k: Int): Boolean {
        var removed = false
        set.write { removed = this.remove(k.toLong()) }
        return removed
    }

    @Operation
    fun snapshot(): String = set.read { "size=${size()} keys=${(1..3).filter { contains(it.toLong()) }}" }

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

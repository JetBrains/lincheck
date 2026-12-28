// xodus-utils 2.0.1 — PersistentBitTreeLongSet: a reader's snapshot contains the key that the writer just added,
// but its size() is still 0. endWrite() publishes the new tree root (volatile) and only then stores the size
// into a plain field (PersistentBitTreeLongSet.kt:189-195); beginRead() reads the root and then the size (line 45).
import jetbrains.exodus.core.dataStructures.persistent.PersistentBitTreeLongSet
import jetbrains.exodus.core.dataStructures.persistent.read
import jetbrains.exodus.core.dataStructures.persistent.write
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBitTreeSnapshotSizeTest {
    private val set = PersistentBitTreeLongSet()

    @Operation(nonParallelGroup = "writer")
    fun add(k: Int): Boolean = set.write { this.add(k.toLong()) }

    @Operation
    fun snapshot(): String = set.read { "size=${size()} keys=${(1..3).filter { contains(it.toLong()) }}" }

    // An empty set; one writer adds 1 while one reader takes a snapshot.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBitTreeSnapshotSizeTest::add, 1) }
                    thread { actor(FindingBitTreeSnapshotSizeTest::snapshot) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { XodusWarmUp.ensure() } }
}

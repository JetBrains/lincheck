// Halo 2.28.0-beta.3 — DefaultIndices/SingleValueIndex: an update that keeps n1's key k1 removes n1 from the index
// and adds it back; a query for k1 running in between finds nothing.
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingIndexUpdateGapTest {
    private val keyIndex = newKeyIndex(false) as SingleValueIndex<Doc, String>
    private val indices = testIndices<Doc>(keyIndex)

    @Operation fun insert(n: Int, k: Int) = indices.insert(Doc("n$n", "k$k"))
    @Operation fun update(n: Int, k: Int) = indices.update(Doc("n$n", "k$k"))
    @Operation fun equal(k: Int): String = sorted(keyIndex.equal("k$k"))

    // n1 has key k1 before, during and after the update: every equal(1) should return [n1].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingIndexUpdateGapTest::insert, 1, 1) }
                parallel {
                    thread { actor(FindingIndexUpdateGapTest::update, 1, 1) }
                    thread { actor(FindingIndexUpdateGapTest::equal, 1) }
                }
                post { actor(FindingIndexUpdateGapTest::equal, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { warmUpIndices() }
    }
}

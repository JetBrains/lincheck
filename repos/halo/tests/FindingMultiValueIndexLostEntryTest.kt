// Halo 2.28.0-beta.3 — DefaultIndices/MultiValueIndex: n1 moves from tag k1 to k2 while n2 is inserted with k1;
// afterwards the index no longer finds n2 under k1.
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMultiValueIndexLostEntryTest {
    private val tagIndex = newTagIndex() as MultiValueIndex<Doc, String>
    private val indices = testIndices<Doc>(tagIndex)

    @Operation fun insert(n: Int, k: Int) = indices.insert(Doc("n$n", "k$k"))
    @Operation fun update(n: Int, k: Int) = indices.update(Doc("n$n", "k$k"))
    @Operation fun equal(k: Int): String = sorted(tagIndex.equal("k$k"))

    // Expected after the parallel part: equal(1) = [n2], equal(2) = [n1].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingMultiValueIndexLostEntryTest::insert, 1, 1) }
                parallel {
                    thread { actor(FindingMultiValueIndexLostEntryTest::update, 1, 2) }
                    thread { actor(FindingMultiValueIndexLostEntryTest::insert, 2, 1) }
                }
                post {
                    actor(FindingMultiValueIndexLostEntryTest::equal, 1)
                    actor(FindingMultiValueIndexLostEntryTest::equal, 2)
                }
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

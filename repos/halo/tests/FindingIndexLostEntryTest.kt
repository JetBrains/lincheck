// Halo 2.28.0-beta.3 — DefaultIndices/SingleValueIndex: n1 leaves key k1 while n2 is inserted with k1; afterwards
// the index no longer finds n2 under k1, although its inverted index says n2 has k1.
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingIndexLostEntryTest {
    private val keyIndex = newKeyIndex(false) as SingleValueIndex<Doc, String>
    private val indices = testIndices<Doc>(keyIndex)

    @Operation fun insert(n: Int, k: Int) = indices.insert(Doc("n$n", "k$k"))
    @Operation fun update(n: Int, k: Int) = indices.update(Doc("n$n", "k$k"))
    @Operation fun equal(k: Int): String = sorted(keyIndex.equal("k$k"))
    @Operation fun keyOf(n: Int): String? = keyIndex.getKey("n$n")

    // Expected after the parallel part: equal(1) = [n2], equal(2) = [n1], keyOf(2) = k1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingIndexLostEntryTest::insert, 1, 1) }
                parallel {
                    thread { actor(FindingIndexLostEntryTest::update, 1, 2) }
                    thread { actor(FindingIndexLostEntryTest::insert, 2, 1) }
                }
                post {
                    actor(FindingIndexLostEntryTest::equal, 1)
                    actor(FindingIndexLostEntryTest::equal, 2)
                    actor(FindingIndexLostEntryTest::keyOf, 2)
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

// Halo 2.28.0-beta.3 — DefaultIndices/LabelIndex: n1 (label p=t) is deleted while n2 is inserted with p=t;
// afterwards p=t no longer lists n2. (A first version with an update of n1 that keeps its label timed out under
// classic at 120 s, see RESULT.md.)
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLabelIndexLostEntryTest {
    private val labelIndex = LabelIndex<Doc>()
    private val indices = testIndices<Doc>(labelIndex)

    @Operation fun insert(n: Int) = indices.insert(Doc("n$n", null, publishedLabel()))
    @Operation fun update(n: Int) = indices.update(Doc("n$n", null, publishedLabel()))
    @Operation fun delete(n: Int) = indices.delete(Doc("n$n", null))
    @Operation fun published(): String = sorted(labelIndex.equal("p", "t"))

    // Expected after the parallel part: published() = [n2].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingLabelIndexLostEntryTest::insert, 1) }
                parallel {
                    thread { actor(FindingLabelIndexLostEntryTest::delete, 1) }
                    thread { actor(FindingLabelIndexLostEntryTest::insert, 2) }
                }
                post { actor(FindingLabelIndexLostEntryTest::published) }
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

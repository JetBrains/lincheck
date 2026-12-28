// Halo 2.28.0-beta.3 — verifier's reduction of the testing agent's tool gap "LabelIndex scenarios time out under
// classic": the agent's FindingLabelIndexLostEntryTest scenario (insert(1); delete(1) || insert(2); published()) on a
// bare LabelIndex, without DefaultIndices and its Caffeine lock cache. If this finishes, the timeout was the cost of
// exploring the larger scenario, not a hang inside LabelIndex code (record keys, streams).
package run.halo.app.extension.index

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class ToolGapLabelIndexTest {
    private val labels = LabelIndex<Doc>()

    /** What DefaultIndices.insert does for this index (DefaultIndices.java:64-69), without the per-name lock. */
    @Operation fun insert(n: Int) {
        val op = labels.prepareInsert(Doc("n$n", null, publishedLabel()))
        op.prepare()
        op.commit()
    }

    /** What DefaultIndices.delete does for this index (DefaultIndices.java:111-116). */
    @Operation fun delete(n: Int) {
        val op = labels.prepareDelete("n$n")
        op.prepare()
        op.commit()
    }

    @Operation fun published(): String = sorted(labels.equal("p", "t"))

    // Sequentially published() = [n2].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(ToolGapLabelIndexTest::insert, 1) }
                parallel {
                    thread { actor(ToolGapLabelIndexTest::delete, 1) }
                    thread { actor(ToolGapLabelIndexTest::insert, 2) }
                }
                post { actor(ToolGapLabelIndexTest::published) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    companion object {
        init { warmUpIndices() }
    }
}

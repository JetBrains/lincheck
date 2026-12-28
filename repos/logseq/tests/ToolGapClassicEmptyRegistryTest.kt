// Tool gap (classic checker false negative), not a finding of its own: the scenario of F1 on an EMPTY registry.
// logseq/logseq @004026859c — logseq.common.defkeywords/defkeywords: two source files that define the same keyword
// are expanded at the same time by two compiler threads, and neither expansion reports the duplicate.
//
// sc and jmm find the interleaving (both threads read the registry at line 22 before either records the keyword at
// line 26). The classic checker exhausts the scenario (142 invocations) without it. Its logs contain no access of
// clojure.lang.Volatile at all (the sc/jmm logs show them at Volatile.java:22 and :26), and its traces show no
// event of the macro's own class either, so the volatile read and write of the registry are not switch points.
// Neither are the lookups in a registry map created during the run: published only through that untracked write,
// the map stays thread-local for the classic checker (out/logs/superseded/: the same scenario with the unrelated
// keyword added by an init-part operation, classic again PASS with 142 invocations). Only reads of objects created
// before the run are switch points inside the macro; FindingDefkeywordsMissedDuplicateTest therefore starts from a
// registry map built before the run (Logseq.REGISTRY_KW3), and classic fails there.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapClassicEmptyRegistryTest {
    companion object { init { Logseq.touch() } }

    init { Logseq.ORIGINAL.reset() }

    /** `(defkeywords :hunt/kw1 {...})` in frontend/worker/undo_redo.cljs. */
    @Operation fun defineInUndoRedo(): String = Logseq.ORIGINAL.define(1, 1)

    /** `(defkeywords :hunt/kw1 {...})` in frontend/worker/sync/const.cljs. */
    @Operation fun defineInSyncConst(): String = Logseq.ORIGINAL.define(2, 1)

    // Empty registry; each thread expands one of the two duplicate definitions.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapClassicEmptyRegistryTest::defineInUndoRedo) }
                    thread { actor(ToolGapClassicEmptyRegistryTest::defineInSyncConst) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

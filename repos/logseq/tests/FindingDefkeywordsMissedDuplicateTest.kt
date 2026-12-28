// logseq/logseq @004026859c — logseq.common.defkeywords/defkeywords: two source files that define the same keyword
// are expanded at the same time by two compiler threads, and neither expansion reports the duplicate.
//
// Check (line 22: `(get @*defined-kws kw)`) and record (line 26: `(vswap! *defined-kws assoc kw current-meta)`) are two
// separate accesses of the volatile registry: both threads can read "not defined yet" before either records the
// keyword. Sequentially, the second expansion throws "keyword already defined somewhere else" (line 25).
// The registry already holds one unrelated keyword (:hunt/kw3 from frontend/common_keywords.cljs, Logseq.REGISTRY_KW3),
// as it does once other namespaces have been compiled; that map, built before the run, also gives the classic
// checker its switch point inside the lookup of line 22 (see ToolGapClassicEmptyRegistryTest).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDefkeywordsMissedDuplicateTest {
    companion object { init { Logseq.touch() } }

    init { Logseq.ORIGINAL.reset(Logseq.REGISTRY_KW3) }

    /** `(defkeywords :hunt/kw1 {...})` in frontend/worker/undo_redo.cljs. */
    @Operation fun defineKw1InUndoRedo(): String = Logseq.ORIGINAL.define(1, 1)

    /** `(defkeywords :hunt/kw1 {...})` in frontend/worker/sync/const.cljs: the duplicate. */
    @Operation fun defineKw1InSyncConst(): String = Logseq.ORIGINAL.define(2, 1)

    // :hunt/kw3 registered; each thread expands one of the two duplicate definitions.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDefkeywordsMissedDuplicateTest::defineKw1InUndoRedo) }
                    thread { actor(FindingDefkeywordsMissedDuplicateTest::defineKw1InSyncConst) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// logseq/logseq @004026859c — logseq.common.defkeywords/defkeywords: two compiler threads expand definitions of two
// different keywords at the same time; `vswap!` is a non-atomic read-modify-write of the volatile registry
// (line 26; clojure.core `vswap!`: "Non-atomically swaps the value of the volatile"), so one keyword is lost, and a
// later duplicate definition of it in a third file is not reported.
// The registry already holds one unrelated keyword (:hunt/kw3 from frontend/common_keywords.cljs, Logseq.REGISTRY_KW3),
// as it does once other namespaces have been compiled; that map, built before the run, also gives the classic
// checker its switch point inside the `assoc` of line 26 (see ToolGapClassicEmptyRegistryTest).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDefkeywordsLostUpdateTest {
    companion object { init { Logseq.touch() } }

    init { Logseq.ORIGINAL.reset(Logseq.REGISTRY_KW3) }

    /** `(defkeywords :hunt/kw1 {...})` in frontend/worker/undo_redo.cljs. */
    @Operation fun defineKw1InUndoRedo(): String = Logseq.ORIGINAL.define(1, 1)

    /** `(defkeywords :hunt/kw2 {...})` in frontend/worker/sync/const.cljs. */
    @Operation fun defineKw2InSyncConst(): String = Logseq.ORIGINAL.define(2, 2)

    /** `(defkeywords :hunt/kw1 {...})` in frontend/common_keywords.cljs: a duplicate of the undo_redo definition. */
    @Operation fun defineKw1InCommonKeywords(): String = Logseq.ORIGINAL.define(3, 1)

    // :hunt/kw3 registered; two new keywords in parallel, then the duplicate of the first one.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDefkeywordsLostUpdateTest::defineKw1InUndoRedo) }
                    thread { actor(FindingDefkeywordsLostUpdateTest::defineKw2InSyncConst) }
                }
                post { actor(FindingDefkeywordsLostUpdateTest::defineKw1InCommonKeywords) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

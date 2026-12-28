// metabase/metabase @94ab3cde — metabase.types.coercion-hierarchies (verifier): the nil symptom of F1 with the writer
// that runs after start-up, a `derive` into the global hierarchy, instead of a strategy registration.
//
// The watch on #'clojure.core/global-hierarchy (coercion_hierarchies.cljc:95-102) runs
// `(reset! base-type-hierarchy* nil)` on the thread of any global `derive` that changes the hierarchy, without the
// lock of base-type-hierarchy (lines 71-80), which reads the cache once to check it (line 74) and again to return it
// (line 80). The derived keywords play no part in coercion: `(derive :model/HuntWidget :metabase/model)` is the shape
// of the top-level forms of Metabase's model namespaces. The strategy is registered before the run, so every
// sequential order answers true.
import clojure.java.api.Clojure
import clojure.lang.IFn
import clojure.lang.Keyword
import clojure.lang.Var
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCoercionHierarchyDeriveTest {
    companion object {
        private val GLOBAL_HIERARCHY: Var
        private val INITIAL_HIERARCHY: Any?
        private val DERIVE: IFn
        private val WIDGET: Keyword = Keyword.intern("model", "HuntWidget")
        private val MODEL: Keyword = Keyword.intern("metabase", "model")

        init {
            Metabase.touch()
            GLOBAL_HIERARCHY = Clojure.`var`("clojure.core", "global-hierarchy") as Var
            INITIAL_HIERARCHY = GLOBAL_HIERARCHY.rawRoot
            DERIVE = (Clojure.`var`("clojure.core", "derive") as Var).deref() as IFn
            // Run the operations once outside the checker, then put the global hierarchy back.
            DERIVE.invoke(WIDGET, MODEL)
            GLOBAL_HIERARCHY.bindRoot(INITIAL_HIERARCHY)
        }
    }

    init {
        // The global hierarchy of a fresh JVM (this fires the var watch, which empties both caches), then the strategy.
        GLOBAL_HIERARCHY.bindRoot(INITIAL_HIERARCHY)
        Metabase.resetCoercionState()
        Metabase.defineTypes(Metabase.STRATEGY_X)
    }

    @Operation fun coercibleFromX(): Boolean = Metabase.coercibleFrom(Metabase.STRATEGY_X)

    /** `(derive :model/HuntWidget :metabase/model)`: changes the global hierarchy. */
    @Operation fun deriveModel() {
        DERIVE.invoke(WIDGET, MODEL)
    }

    // The first call builds the cache; then one thread asks again while the other derives into the global hierarchy.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCoercionHierarchyDeriveTest::coercibleFromX) }
                parallel {
                    thread { actor(FindingCoercionHierarchyDeriveTest::coercibleFromX) }
                    thread { actor(FindingCoercionHierarchyDeriveTest::deriveModel) }
                }
                post { actor(FindingCoercionHierarchyDeriveTest::coercibleFromX) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

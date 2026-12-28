// metabase/metabase @94ab3cde — metabase.types.coercion-hierarchies: a reader that is rebuilding the base-type
// hierarchy while `define-types!` registers a strategy stores the hierarchy built from the old strategy map after
// the watch has emptied the cache, so the cache keeps a hierarchy without the strategy for good.
//
// base-type-hierarchy (coercion_hierarchies.cljc:71-80): `(when-not @cache (locking cache (when-not @cache
// (reset! cache (build-hierarchy ... @strategy->allowed-base-types ...)))))`. define-types! (lines 43-48) swaps
// strategy->allowed-base-types; its watch (lines 106-111) runs `(reset! base-type-hierarchy* nil)` without the lock.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCoercionHierarchyStaleTest {
    companion object { init { Metabase.touch() } }

    init { Metabase.resetCoercionState() }

    @Operation fun defineX() = Metabase.defineTypes(Metabase.STRATEGY_X)
    @Operation fun coercibleFromX(): Boolean = Metabase.coercibleFrom(Metabase.STRATEGY_X)

    // Empty caches; one thread asks whether :type/HuntText may be coerced with the strategy while the other
    // registers it; afterwards the strategy is registered, so the answer must be true.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCoercionHierarchyStaleTest::coercibleFromX) }
                    thread { actor(FindingCoercionHierarchyStaleTest::defineX) }
                }
                post { actor(FindingCoercionHierarchyStaleTest::coercibleFromX) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

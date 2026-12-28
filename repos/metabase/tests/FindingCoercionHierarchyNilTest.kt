// metabase/metabase @94ab3cde — metabase.types.coercion-hierarchies: `base-type-hierarchy` returns nil when the
// cache is emptied between its check and its return, and the caller's `isa?` throws a NullPointerException.
//
// base-type-hierarchy (coercion_hierarchies.cljc:71-80) reads the cache atom twice: `(when-not @base-type-hierarchy*
// ...)` on line 74, then `@base-type-hierarchy*` on line 80 as the return value. The watch of
// strategy->allowed-base-types (lines 106-111) runs `(reset! base-type-hierarchy* nil)` on the thread of
// `define-types!` (lines 43-48), without the lock. The cache is already built here, so the reader takes the fast
// path; `types/is-coercible-from?` (src/metabase/types/core.cljc:509) passes the result to `isa?` as Metabase does.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCoercionHierarchyNilTest {
    companion object { init { Metabase.touch() } }

    init { Metabase.resetCoercionState() }

    @Operation fun defineX() = Metabase.defineTypes(Metabase.STRATEGY_X)
    @Operation fun coercibleFromX(): Boolean = Metabase.coercibleFrom(Metabase.STRATEGY_X)

    // The first call builds the cache (without the strategy); then one thread asks again while the other registers
    // the strategy. Every sequential order returns false or true from the parallel call, and true afterwards.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingCoercionHierarchyNilTest::coercibleFromX) }
                parallel {
                    thread { actor(FindingCoercionHierarchyNilTest::coercibleFromX) }
                    thread { actor(FindingCoercionHierarchyNilTest::defineX) }
                }
                post { actor(FindingCoercionHierarchyNilTest::coercibleFromX) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

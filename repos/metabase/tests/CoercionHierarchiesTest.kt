// metabase/metabase @94ab3cde — metabase.types.coercion-hierarchies (src/metabase/types/coercion_hierarchies.cljc).
//
// Two hierarchy caches built with double-checked locking over atoms (lines 68-92) and emptied by watches when their
// sources change (lines 94-118): `define-types!` swaps the strategy maps (lines 43-48), whose watches reset the
// caches to nil; the next reader rebuilds them from the strategy maps and the global hierarchy.
//
// Contract: "atom is nil => rebuild the hierarchy" (line 66), "rebuild coercion hierarchies if the type map atoms
// change" (line 104); `base-type-hierarchy` is "The global hierarchy, with coercion strategies added as ancestors of
// their allowed base type(s)" (line 72). A reader that starts after `define-types!` returned must see the strategy.
//
// The state is global (defonce atoms); every test instance resets it to that of a freshly loaded namespace.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class CoercionHierarchiesTest {
    companion object { init { Metabase.touch() } }

    init { Metabase.resetCoercionState() }

    @Operation fun defineX() = Metabase.defineTypes(Metabase.STRATEGY_X)
    @Operation fun defineY() = Metabase.defineTypes(Metabase.STRATEGY_Y)
    @Operation fun coercibleFromX(): Boolean = Metabase.coercibleFrom(Metabase.STRATEGY_X)
    @Operation fun coercibleFromY(): Boolean = Metabase.coercibleFrom(Metabase.STRATEGY_Y)
    @Operation fun coercibleToX(): Boolean = Metabase.coercibleTo(Metabase.STRATEGY_X)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

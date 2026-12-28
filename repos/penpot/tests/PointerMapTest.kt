// penpot/penpot @31c139b4 — app.util.pointer-map/PointerMap (backend/src/app/util/pointer_map.clj): a page or
// component of a file whose content lives in a separate row and is loaded on first access. Every accessor runs
// `(when-not loaded? (load! this))` and then reads `odata` (lines 137-246); `load!` stores the loaded map into
// `odata` and then sets `loaded?` (lines 114-117). Both are plain mutable fields (`^:unsynchronized-mutable`,
// lines 91-93) and nothing synchronizes the load: a hand-rolled lazy initialisation without a lock or volatile.
//
// The loader stands in for the backend's `*load-fn*` (see Penpot.FragmentLoader); the pointer starts unloaded,
// as the fressian read handler creates it. Sequentially every lookup sees the loaded fragment {:a 1, :b 2}.
import clojure.lang.IPersistentMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class PointerMapTest {
    companion object { init { Penpot.touch() } }

    private val pointer: IPersistentMap = Penpot.newPointer()

    @Operation fun getA(): Any? = pointer.valAt(Penpot.KA)
    @Operation fun count(): Int = pointer.count()
    @Operation fun loaded(): Boolean = Penpot.pmapLoaded.invoke(pointer) as Boolean

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            // Two first accesses at the same time.
            addCustomScenario {
                parallel {
                    thread { actor(PointerMapTest::getA) }
                    thread { actor(PointerMapTest::getA) }
                }
                post { actor(PointerMapTest::count) }
            }
            // A thread that sees the pointer loaded by the other one, then reads its content.
            addCustomScenario {
                parallel {
                    thread { actor(PointerMapTest::getA) }
                    thread { actor(PointerMapTest::loaded); actor(PointerMapTest::count) }
                }
                post { actor(PointerMapTest::getA) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

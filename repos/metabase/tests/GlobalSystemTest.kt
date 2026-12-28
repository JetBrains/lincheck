// metabase/metabase @94ab3cde — metabase.global-system.system (src/metabase/global_system/system.clj:25-294) with
// metabase.global-system.mutable-component: one component of the global system, started on first use.
//
// `start!` (lines 213-245) reads the root through the `roots` atom, and when it is nil takes the component's slot
// lock (a monitor on an object of the `root-locks` ConcurrentHashMap, lines 60-75), checks again, runs `start`,
// registers the component and publishes the root. `stop!` (lines 269-294) unregisters the component and resets the
// root to nil under the same lock, then calls the stop function outside it. `mc/reset!` writes the root under it.
//
// Contract: ensure-started! — "Threads racing to start the component start it once." (line 256); "If `start` throws,
// nothing is installed"; stop! — "Stop the component behind `handle` if [[start!]] started it, and return true if
// there was one to stop. It is unregistered and its root set back to nil." (lines 270-271); slot-lock — "Every write
// to the slot holds it too, so no write lands inside such a section." (mutable_component.clj:39).
// Left out by contract: ensure-started! while a stop function is running throws "Component is stopping"
// (lines 228-229, 273-274: "Any of them that tries to start this component meanwhile gets an exception"), so stop
// is not mixed with ensureStarted in the random scenarios, only in custom ones where nothing is running yet.
//
// The registries are global (defonce atoms); every test instance resets them to those of a freshly loaded
// namespace and installs the component's root as nil.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class GlobalSystemTest {
    companion object { init { Metabase.touch() } }

    private val handle = Metabase.resetGlobalSystem()
    private val start = Metabase.CountingStart()

    /** The started (or already running) value; the start function returns how often it has run. */
    @Operation fun ensureStarted(): Any? = Metabase.ensureStarted(handle, start)

    @Operation fun value(): Any? = handle.deref()

    @Operation fun reset(@Param(gen = IntGen::class, conf = "5:6") v: Int): Any? = Metabase.reset(handle, v.toLong())

    @Operation fun stop(): Boolean = Metabase.stop(handle)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // Two threads race to start the component.
            addCustomScenario {
                parallel {
                    thread { actor(GlobalSystemTest::ensureStarted) }
                    thread { actor(GlobalSystemTest::ensureStarted) }
                }
                post { actor(GlobalSystemTest::value) }
            }
            // A start races with a write of the root and a read.
            addCustomScenario {
                parallel {
                    thread { actor(GlobalSystemTest::ensureStarted); actor(GlobalSystemTest::value) }
                    thread { actor(GlobalSystemTest::reset, 5); actor(GlobalSystemTest::ensureStarted) }
                }
                post { actor(GlobalSystemTest::value) }
            }
            // A start races with a stop of a component that is not running yet.
            addCustomScenario {
                parallel {
                    thread { actor(GlobalSystemTest::ensureStarted) }
                    thread { actor(GlobalSystemTest::stop) }
                }
                post { actor(GlobalSystemTest::value); actor(GlobalSystemTest::stop) }
            }
            // Two stops of a running component, and a write racing with them.
            addCustomScenario {
                initial { actor(GlobalSystemTest::ensureStarted) }
                parallel {
                    thread { actor(GlobalSystemTest::stop) }
                    thread { actor(GlobalSystemTest::stop); actor(GlobalSystemTest::reset, 6) }
                }
                post { actor(GlobalSystemTest::value); actor(GlobalSystemTest::ensureStarted) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

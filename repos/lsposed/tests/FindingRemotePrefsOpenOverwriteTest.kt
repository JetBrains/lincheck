// LSPosed @df74d83e — org.lsposed.lspd.impl.LSPosedRemotePreferences (core), the hooked process's view of a module's
// remote preferences. The constructor asks the daemon for the group (requestRemotePreferences, line 51), which
// subscribes `callback` to later changes, and only then copies the returned snapshot into mMap (lines 52-54).
// A change that the daemon delivers to `callback` in between (onUpdate on a binder thread, lines 28-47) is overwritten
// by the older snapshot: the hooked process keeps the old value, and no listener ever hears of the new one.
// The daemon is a fake whose open and commit are each atomic, so the lost change comes from the client.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.lsposed.lspd.impl.LSPosedRemotePreferences

class FindingRemotePrefsOpenOverwriteTest {
    private val daemon = AtomicFakeDaemon()
    @Volatile private var prefs: LSPosedRemotePreferences? = null

    /** The hooked process opens group "g": `new LSPosedRemotePreferences(service, "g")` (LSPosedContext.java:304-306). */
    @Operation fun open() {
        prefs = LSPosedRemotePreferences(daemon, "g")
    }

    /** The module app commits "a" = [v]; the daemon stores it and sends the diff to every subscriber. */
    @Operation fun commit(v: Int) = daemon.commit("a", v)

    /** The hooked process reads "a": `getInt("a", -1)`; -2 if it has not opened the group. */
    @Operation fun read(): Int = prefs?.getInt("a", -1) ?: -2

    // "a" = 0 is stored; the hooked process opens the group while the module app commits "a" = 1.
    // In either order the hooked process must end up with 1.
    // The operations copy and walk HashMaps (16 buckets): raise the classic checker's forced switch after 10 loop
    // iterations, which otherwise replays interleavings it cannot reproduce (GUIDE-RUN3.md §6).
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingRemotePrefsOpenOverwriteTest::commit, 0) }
                parallel {
                    thread { actor(FindingRemotePrefsOpenOverwriteTest::open) }
                    thread { actor(FindingRemotePrefsOpenOverwriteTest::commit, 1) }
                }
                post { actor(FindingRemotePrefsOpenOverwriteTest::read) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Shizuku-API @a27f6e41 (the `api` submodule of Shizuku @b844bc49) — rikka.shizuku.server.ClientManager:
// findClient() walks the synchronized client list with an iterator but without the list's lock
// (ClientManager.java:41-46). When another client dies during the walk, its death recipient removes it
// (line 74): the walk either throws ConcurrentModificationException or ends early, and findClient() returns null
// for a client that is attached the whole time. Callers turn null into "Not an attached client"
// (requireClient, line 56-58) or a SecurityException (Service.enforceCallingPermission).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.server.ClientManager

class FindingClientManagerSkipsClientTest {
    private val manager = ClientManager(EmptyConfigManager())
    private val apps = arrayOf(FakeClientApp(), FakeClientApp(), FakeClientApp(), FakeClientApp())

    /** Process [pid] of the app attaches: `addClient(uid, pid, app, "app", 13)`; false if it failed. */
    @Operation fun attach(pid: Int): Boolean = manager.addClient(UID, pid, apps[pid], "app", 13) != null

    /** Process [pid] dies: the binder driver runs its death recipients. */
    @Operation fun die(pid: Int) = apps[pid].binder.die()

    /** An API call from process [pid] looks its client up: `findClient(uid, pid)`; the pid found, or null. */
    @Operation fun find(pid: Int): Int? = manager.findClient(UID, pid)?.pid

    // Processes 2 and 3 are attached; process 3 makes an API call while process 2 dies. Process 3 must be found.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingClientManagerSkipsClientTest::attach, 2)
                    actor(FindingClientManagerSkipsClientTest::attach, 3)
                }
                parallel {
                    thread { actor(FindingClientManagerSkipsClientTest::find, 3) }
                    thread { actor(FindingClientManagerSkipsClientTest::die, 2) }
                }
                post { actor(FindingClientManagerSkipsClientTest::find, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val UID = 10_123
    }
}

// Shizuku-API @a27f6e41 (the `api` submodule of Shizuku @b844bc49, compiled into the Shizuku server; not published)
// — rikka.shizuku.server.ClientManager (server-shared/src/main/java/rikka/shizuku/server/ClientManager.java): the
// server's list of attached client processes. Binder threads add clients (attachApplication -> addClient) and look
// them up on every API call (findClient/requireClient, e.g. Service.enforceCallingPermission); a client's death
// recipient removes it (line 74). The list is a Collections.synchronizedList; findClient() iterates it without
// holding its lock (lines 41-46).
//
// Collaborators: EmptyConfigManager (no stored permissions) and one FakeClientApp per pid, whose DyingBinder calls
// the death recipients when the test kills the process.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.server.ClientManager

@Param(name = "pid", gen = IntGen::class, conf = "2:3")
class ClientManagerTest {
    private val manager = ClientManager(EmptyConfigManager())
    private val apps = arrayOf(FakeClientApp(), FakeClientApp(), FakeClientApp(), FakeClientApp())

    /** Process [pid] of the app attaches: `addClient(uid, pid, app, "app", 13)`; false if it failed. */
    @Operation fun attach(@Param(name = "pid") pid: Int): Boolean =
        manager.addClient(UID, pid, apps[pid], "app", 13) != null

    /** Process [pid] dies: the binder driver runs its death recipients. */
    @Operation fun die(@Param(name = "pid") pid: Int) = apps[pid].binder.die()

    /** An API call from process [pid] looks its client up: `findClient(uid, pid)`; the pid found, or null. */
    @Operation fun find(@Param(name = "pid") pid: Int): Int? = manager.findClient(UID, pid)?.pid

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val UID = 10_123
    }
}

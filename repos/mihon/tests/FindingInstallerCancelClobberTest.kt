// mihon @ 2cf5477 — Installer: a cancellation of the entry being installed overlaps that entry's install result.
// The result is handled for entry 2 and continueQueue starts entry 3; then cancelQueue clears waitingInstall with an
// unconditional store (Installer.kt:138), erasing entry 3, and its checkQueue finds the queue empty and stops the
// service (line 98) while entry 3 is still being installed and stays "Installing".
// Installer.kt:130 promises that a cancellation "mustn't hit another extension's install".
//
// cancelQueue reads waitingInstall (line 129) and acts on that snapshot: queue.remove (line 135), the store of null
// (line 138), checkQueue (line 139). In between, continueQueue on the main thread takes entry 2 (line 79) and
// checkQueue moves entry 3 into waitingInstall (line 101) and calls processEntry (line 104).
//
// Entry 2 is being installed, entry 3 is queued. cancel(2) (any thread) || installed() (main thread), then checkClobber().
// checkClobber() throws exactly when entry 2's result reached entry 2 (updateInstallStep(2, Installed) was called),
// entry 3 is reported Installing, and entry 3 is not the active entry or the service was stopped: the cancel of 2 hit
// 3's install. Sequentially checkClobber() returns "ok": cancel(2) first never reports 2 Installed (the result then
// goes to entry 3); installed() first leaves entry 3 active and the service running, and cancel(2) finds nothing.
// (A first version compared the whole state for linearizability; classic then reported an outcome where the result
// of entry 2 is dropped, and sc/jmm one where it goes to entry 3: out/logs/first-version/. A second version kept the
// step history in a ConcurrentLinkedQueue: classic failed as here, sc/jmm timed out: out/logs/second-version/.)
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import eu.kanade.tachiyomi.extension.model.InstallStep
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Records the last step of ids 0..4 in an array (cheaper for the experimental checker than a ConcurrentHashMap),
 * and whether entry 2's install result was reported for entry 2.
 */
class SlotExtensionManager : RecordingExtensionManager() {
    val slots = AtomicReferenceArray<String>(5)
    val result2 = AtomicBoolean()
    override fun setInstalling(downloadId: Long) {
        slots.set(downloadId.toInt(), "Installing")
    }
    override fun updateInstallStep(downloadId: Long, step: InstallStep) {
        if (downloadId == 2L && step == InstallStep.Installed) result2.set(true)
        slots.set(downloadId.toInt(), step.toString())
    }
    fun reset() {
        var i = 0
        while (i < 5) { slots.set(i, null); i++ }
        result2.set(false)
    }
}

class FindingInstallerCancelClobberTest {
    private val manager = SlotExtensionManager()
    private val f = InstallerFixture(manager).also { manager.reset() }

    @Operation(nonParallelGroup = "main") fun add(id: Long) = f.add(id)
    @Operation(nonParallelGroup = "main") fun installed() = f.installed()
    @Operation fun cancel(id: Long) = f.cancel(id)

    @Operation fun checkClobber(): String {
        val active = f.installer.activeId()
        val stops = f.service.stops.get()
        val step3 = manager.slots.get(3)
        if (manager.result2.get() && step3 == "Installing" && (active != 3L || stops > 0)) {
            throw IllegalStateException(
                "cancel(2) hit entry 3: 2=${manager.slots.get(2)} 3=$step3 active=$active stops=$stops",
            )
        }
        return "ok"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial {
                    actor(FindingInstallerCancelClobberTest::add, 2L)
                    actor(FindingInstallerCancelClobberTest::add, 3L)
                }
                parallel {
                    thread { actor(FindingInstallerCancelClobberTest::cancel, 2L) }
                    thread { actor(FindingInstallerCancelClobberTest::installed) }
                }
                post { actor(FindingInstallerCancelClobberTest::checkClobber) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { InstallerFixture.warmUp() }
    }
}

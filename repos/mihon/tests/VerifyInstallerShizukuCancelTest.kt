// Verifier's variant of FindingInstallerCancelClobberTest (F1): the same scenario and checkClobber(), but the installer
// overrides cancelEntry with ShizukuInstaller's own rule, verbatim (ShizukuInstaller.kt:134-135 at 2cf5477):
//   // Don't cancel if entry is already started installing
//   override fun cancelEntry(entry: Entry): Boolean = getActiveEntry() != entry
// TestInstaller keeps the base class's `true`; this variant shows that F1 does not depend on that stub choice: a
// cancelEntry that refuses the entry still in waitingInstall lets the cancel through only after continueQueue has
// taken it, which is exactly F1's window.
import android.app.Service
import eu.kanade.tachiyomi.extension.installer.Installer
import eu.kanade.tachiyomi.extension.model.InstallStep
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ShizukuRuleInstaller(service: Service) : Installer(service) {
    override var ready = true

    // Don't cancel if entry is already started installing
    override fun cancelEntry(entry: Entry): Boolean = getActiveEntry() != entry

    fun activeId(): Long? = getActiveEntry()?.downloadId
}

class VerifyInstallerShizukuCancelTest {
    private val manager = SlotExtensionManager()
    private val service = FakeService(manager)
    private val installer = ShizukuRuleInstaller(service)
    private val uri = FakeUri()

    @Suppress("UNCHECKED_CAST")
    private val cancelListener = CANCEL_LISTENER.get(installer) as (Long) -> Unit

    init {
        installer.onDestroy() // unregister from the static set; the test calls the listener directly
        installer.processEntry(Installer.Entry(0, uri)) // initialise the Kotlin `lazy` outside the operations
        manager.reset()
    }

    @Operation(nonParallelGroup = "main") fun add(id: Long) = installer.addToQueue(id, uri)
    @Operation(nonParallelGroup = "main") fun installed() = installer.continueQueue(InstallStep.Installed)
    @Operation fun cancel(id: Long) = cancelListener(id)

    @Operation fun checkClobber(): String {
        val active = installer.activeId()
        val stops = service.stops.get()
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
                    actor(VerifyInstallerShizukuCancelTest::add, 2L)
                    actor(VerifyInstallerShizukuCancelTest::add, 3L)
                }
                parallel {
                    thread { actor(VerifyInstallerShizukuCancelTest::cancel, 2L) }
                    thread { actor(VerifyInstallerShizukuCancelTest::installed) }
                }
                post { actor(VerifyInstallerShizukuCancelTest::checkClobber) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    companion object {
        private val CANCEL_LISTENER = Installer::class.java.getDeclaredField("cancelListener")
            .apply { isAccessible = true }

        init {
            InstallerFixture.warmUp()
            // Sequential control: cancel(2) is refused while 2 is active, then 2 completes and 3 starts.
            val t = VerifyInstallerShizukuCancelTest()
            t.add(2); t.add(3); t.cancel(2); t.installed()
            check(t.checkClobber() == "ok" && t.installer.activeId() == 3L && t.service.stops.get() == 0)
        }
    }
}

// mihon @ 2cf5477 — Installer (eu.kanade.tachiyomi.extension.installer.Installer): the extension install queue.
// Contract (Installer.kt:26, 130, 163): "Guarded by itself: cancellation comes from any thread, not only main";
// "Every new install cancels its own previous attempt first, which mustn't hit another extension's install";
// cancelInstallQueue "Runs on the calling thread, so the cancellation is done by the time this returns."
// addToQueue (ExtensionInstallService.onStartCommand) and continueQueue (install result broadcast) run on the main
// thread: they share a non-parallel group. cancel may run on any thread.
//
// Every scenario starts with add(2), add(3): entry 2 is being installed, entry 3 is queued.
// Custom scenarios, in order: three controls, then cancel(2) || cancel(3) (an entry promoted while it is cancelled).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class InstallerQueueTest {
    private val f = InstallerFixture()

    @Operation(nonParallelGroup = "main") fun add(id: Long) = f.add(id)
    @Operation(nonParallelGroup = "main") fun installed() = f.installed()
    @Operation fun cancel(id: Long) = f.cancel(id)
    @Operation fun state(): String = f.state()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // Control: cancel a queued entry while another is queued. Both orders: "active=2 2=Installing 3=Idle 4=Error".
            addCustomScenario {
                initial { actor(InstallerQueueTest::add, 2L); actor(InstallerQueueTest::add, 3L) }
                parallel {
                    thread { actor(InstallerQueueTest::cancel, 3L) }
                    thread { actor(InstallerQueueTest::add, 4L) }
                }
                post { actor(InstallerQueueTest::state) }
            }
            // Control: cancel the active entry while another is queued. Both orders: "active=3 2=Idle 3=Installing 4=Error".
            addCustomScenario {
                initial { actor(InstallerQueueTest::add, 2L); actor(InstallerQueueTest::add, 3L) }
                parallel {
                    thread { actor(InstallerQueueTest::cancel, 2L) }
                    thread { actor(InstallerQueueTest::add, 4L) }
                }
                post { actor(InstallerQueueTest::state) }
            }
            // Control: cancel an unknown id while the queue moves on. Both orders: "active=3 2=Installed 3=Installing".
            addCustomScenario {
                initial { actor(InstallerQueueTest::add, 2L); actor(InstallerQueueTest::add, 3L) }
                parallel {
                    thread { actor(InstallerQueueTest::cancel, 4L) }
                    thread { actor(InstallerQueueTest::installed) }
                }
                post { actor(InstallerQueueTest::state) }
            }
            // Two cancellations from two threads. Both orders: "active=null 2=Idle 3=Idle 4=- stops=1".
            addCustomScenario {
                initial { actor(InstallerQueueTest::add, 2L); actor(InstallerQueueTest::add, 3L) }
                parallel {
                    thread { actor(InstallerQueueTest::cancel, 2L) }
                    thread { actor(InstallerQueueTest::cancel, 3L) }
                }
                post { actor(InstallerQueueTest::state) }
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

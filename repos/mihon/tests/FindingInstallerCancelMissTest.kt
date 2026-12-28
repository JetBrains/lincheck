// mihon @ 2cf5477 — Installer: a cancellation of a queued entry that overlaps the install result of the entry before
// it is lost: the cancelled entry is installed anyway, and cancelInstallQueue returns as if it were done.
//
// cancelQueue reads waitingInstall first (Installer.kt:129) and searches the queue after (line 131). In between,
// continueQueue on the main thread (line 79) and checkQueue (lines 101-102) move the entry from the queue into
// waitingInstall. The search no longer finds it in the queue, and the stale waitingInstall value (the entry before)
// has another id, so cancelQueue returns at line 133 without cancelling anything.
//
// Entry 2 is being installed, entry 3 is queued. cancel(3) (any thread) || installed() (main thread). Both sequential
// orders give "active=null 2=Installed 3=Idle 4=- stops=1": entry 3 is cancelled whether it is queued or active.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingInstallerCancelMissTest {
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
            addCustomScenario {
                initial {
                    actor(FindingInstallerCancelMissTest::add, 2L)
                    actor(FindingInstallerCancelMissTest::add, 3L)
                }
                parallel {
                    thread { actor(FindingInstallerCancelMissTest::cancel, 3L) }
                    thread { actor(FindingInstallerCancelMissTest::installed) }
                }
                post { actor(FindingInstallerCancelMissTest::state) }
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

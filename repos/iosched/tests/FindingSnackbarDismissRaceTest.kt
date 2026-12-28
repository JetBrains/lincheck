// google/iosched @738e1e00 — SnackbarMessageManager: a message added while the UI dismisses the shown Snackbar is
// lost (never shown), and the message list can be left corrupted so that every later addMessage fails.
// One message (request id 2) is shown. The UI thread dismisses it while a Dispatchers.Default worker runs the body
// of addMessage for request id 3. Then a third change (request id 4) is reported. In every sequential order the
// manager shows message 3 after the parallel part (the dismissal promotes the next pending message, or the add finds
// no message shown and shows its own), and the third addMessage succeeds.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSnackbarDismissRaceTest {
    private val manager = newSnackbarMessageManager()

    @Operation fun add(id: Int): String = manager.addFor(id)
    @Operation fun dismiss(): String? = manager.dismissShown()
    @Operation fun current(): String? = manager.shownId()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingSnackbarDismissRaceTest::add, 2) }
                parallel {
                    thread { actor(FindingSnackbarDismissRaceTest::dismiss) }
                    thread { actor(FindingSnackbarDismissRaceTest::add, 3) }
                }
                post {
                    actor(FindingSnackbarDismissRaceTest::current)
                    actor(FindingSnackbarDismissRaceTest::add, 4)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

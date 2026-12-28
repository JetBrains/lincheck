// google/iosched @738e1e00 — SnackbarMessageManager: two addMessage bodies running on two Dispatchers.Default workers
// lose one of the messages or end a coroutine with an exception.
// Nothing is shown. Two view models add the messages of two different changes (request ids 2 and 3); then the UI
// dismisses the Snackbar it shows. In every sequential order the dismissal shows the other message.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSnackbarConcurrentAddTest {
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
                parallel {
                    thread { actor(FindingSnackbarConcurrentAddTest::add, 2) }
                    thread { actor(FindingSnackbarConcurrentAddTest::add, 3) }
                }
                post {
                    actor(FindingSnackbarConcurrentAddTest::dismiss)
                    actor(FindingSnackbarConcurrentAddTest::current)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

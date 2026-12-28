// google/iosched @738e1e00 — SnackbarMessageManager (mobile/.../ui/messages/SnackbarMessageManager.kt), the app-wide
// @Singleton queue of Snackbar messages. KDoc, lines 33-42: "A single source of Snackbar messages related to
// reservations. Only shows one Snackbar related to one change across all screens. Emits new values on request (when
// a Snackbar is dismissed and ready to show a new message)".
// addMessage (lines 61-79) runs its body in `coroutineScope.launch`, on the @ApplicationScope scope, which the app
// binds to Dispatchers.Default (AppModule.kt:72-77): view models call it from the main thread and the body runs on a
// worker thread. removeMessageAndLoadNext (lines 87-93) runs on the main thread, from the Snackbar's dismiss listener
// (SnackbarMessageFragmentExtensions.kt:49-52). Both touch the plain `messages` ArrayList (line 56) and do
// check-then-act on `_currentSnackbar` (loadNext, lines 81-85) without a lock.
// Roles: add may run in parallel with anything (one worker per call); dismiss is the UI thread (one at a time).
import com.google.samples.apps.iosched.ui.messages.SnackbarMessageManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "id", gen = IntGen::class, conf = "2:3")
class SnackbarMessageManagerTest {
    private val manager: SnackbarMessageManager = newSnackbarMessageManager()

    /** A view model reports a change (`addMessage`); the launched body runs at once, in this thread. */
    @Operation fun add(@Param(name = "id") id: Int): String = manager.addFor(id)

    /** The UI thread dismisses the Snackbar it shows. */
    @Operation(nonParallelGroup = "main") fun dismiss(): String? = manager.dismissShown()

    /** The message the Snackbar shows now. */
    @Operation fun current(): String? = manager.shownId()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

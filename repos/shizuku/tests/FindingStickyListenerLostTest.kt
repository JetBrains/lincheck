// Shizuku-API @a27f6e41 (the `api` submodule of Shizuku @b844bc49; identical to dev.rikka.shizuku:api:13.1.5) —
// rikka.shizuku.Shizuku, the client library of every Shizuku app, also used by the Shizuku manager
// (ShizukuManagerProvider.kt:59). addBinderReceivedListenerSticky() reads the plain static flag `binderReady`
// outside any lock and only then adds the listener under the RECEIVED_LISTENERS monitor (Shizuku.java:273-286).
// When the server's bindApplication() runs at the same time on a binder thread, it can walk the listener list
// before the listener is in it and set `binderReady` after the flag was read (Shizuku.java:301-316):
// the listener is never called, although the binder is ready.
import android.os.Handler
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.Shizuku

class FindingStickyListenerLostTest {
    private val handler = Handler()
    private var calls = 0
    private val listener = Shizuku.OnBinderReceivedListener { calls++ }

    init { ShizukuStatics.reset() }

    /** The app registers its listener, to be called on [handler]: `Shizuku.addBinderReceivedListenerSticky`. */
    @Operation fun addSticky() = Shizuku.addBinderReceivedListenerSticky(listener, handler)

    /** The Shizuku server calls `bindApplication` on the app's binder: the binder is ready. */
    @Operation fun bind() = ShizukuStatics.bindApplication()

    /** The handler's thread runs what was posted to it; returns how many times the listener has been called. */
    @Operation fun deliveries(): Int {
        handler.runPendingStub()
        return calls
    }

    // In either order of the two calls the listener is called once: "1".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStickyListenerLostTest::addSticky) }
                    thread { actor(FindingStickyListenerLostTest::bind) }
                }
                post { actor(FindingStickyListenerLostTest::deliveries) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

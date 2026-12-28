// google-ai-edge/gallery @ ec4f562d — NetworkGenerationTracker (worker/DownloadNetworkMonitor.kt:40-95): counts the
// changes of the device's default network so that the model downloads never compare throughputs measured on
// different networks. KDoc, lines 37-38: "It is thread-safe: the events come from the system's callback thread, and
// the generation is read by the downloads." The three event handlers are @Synchronized and update plain fields plus
// the @Volatile `generation` (lines 42-44, `generation++` at 66, 79, 91); downloads read `generation` without the lock
// (DownloadWorker.kt:530, `networkGeneration = { networkGenerationTracker.generation }`).
// Two network ids (2 and 3) and two transport sets (Wi-Fi, cellular) make the events collide. The handlers are
// allowed to run in parallel (the class synchronizes them and calls itself thread-safe without restriction), which
// is stronger than the app's single callback thread.
import com.google.ai.edge.gallery.worker.NetworkGenerationTracker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "net", gen = IntGen::class, conf = "2:3")
class NetworkGenerationTrackerTest {
    private val tracker = NetworkGenerationTracker()

    /** ConnectivityManager.NetworkCallback.onAvailable (DownloadNetworkMonitor.kt:143-145). */
    @Operation fun onAvailable(@Param(name = "net") id: Int) = tracker.onAvailable(id.toLong())

    /** NetworkCallback.onLost (lines 147-149). */
    @Operation fun onLost() = tracker.onLost()

    /**
     * NetworkCallback.onCapabilitiesChanged (lines 151-163). The transport set is built here, per call, as
     * `TRACKED_TRANSPORTS.filter { … }.toSet()` builds it in the app: {TRANSPORT_WIFI = 1} or {TRANSPORT_CELLULAR = 0}.
     */
    @Operation fun onCapabilitiesChanged(@Param(name = "net") id: Int, wifi: Boolean, notMetered: Boolean) =
        tracker.onCapabilitiesChanged(
            networkId = id.toLong(),
            transports = java.util.Collections.singleton(if (wifi) 1 else 0),
            notMetered = notMetered,
        )

    /** A download reads the generation (DownloadWorker.kt:530). */
    @Operation fun generation(): Long = tracker.generation

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // The app's first network, then a switch to another network racing with its capabilities update
            // and with a download reading the generation.
            addCustomScenario {
                initial { actor(NetworkGenerationTrackerTest::onAvailable, 2) }
                parallel {
                    thread {
                        actor(NetworkGenerationTrackerTest::onCapabilitiesChanged, 2, true, true)
                        actor(NetworkGenerationTrackerTest::onAvailable, 3)
                    }
                    thread {
                        actor(NetworkGenerationTrackerTest::generation)
                        actor(NetworkGenerationTrackerTest::onCapabilitiesChanged, 3, false, false)
                        actor(NetworkGenerationTrackerTest::generation)
                    }
                }
                post { actor(NetworkGenerationTrackerTest::generation) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

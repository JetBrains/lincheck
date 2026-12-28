// Shizuku @b844bc49 — rikka.shizuku.server.ApkChangedObservers (server/src/main/java/rikka/shizuku/server/
// ApkChangedObservers.kt): the server's registry of inotify watches on the APK directories of the apps that run
// user services. The binder threads call start()/stop() when a user service record is created or removed
// (ShizukuUserServiceManager.java:70, 79); the FileObserver thread calls stop() and start() again when an app is
// upgraded (ShizukuUserServiceManager.java:64-65).
//
// stop() iterates the Collections.synchronizedMap without holding its lock (line 34). A start() for another
// directory that runs at the same time adds an entry (line 22), and the iteration throws
// ConcurrentModificationException: stop() gives up before it has stopped anything.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import rikka.shizuku.server.ApkChangedObservers

class FindingApkObserversStopCmeTest {
    private val listeners = arrayOf(TestApkListener(0), TestApkListener(1), TestApkListener(2), TestApkListener(3))

    init { ApkRegistry.reset() }

    /** A user service record of package [dir] is created: `ApkChangedObservers.start(sourceDir, listener)`. */
    @Operation fun start(dir: Int, listener: Int) = ApkChangedObservers.start(ApkRegistry.apk(dir), listeners[listener])

    /** The record of [listener] is removed: `ApkChangedObservers.stop(listener)`. */
    @Operation fun stop(listener: Int) = ApkChangedObservers.stop(listeners[listener])

    /** The registry: `p<dir>:[listeners]` per observed directory, `!` = no longer watching. */
    @Operation fun state(): String = ApkRegistry.state()

    // Package 2 has a user service (listener 2); its record is removed while a record of package 3 is created.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingApkObserversStopCmeTest::start, 2, 2) }
                parallel {
                    thread { actor(FindingApkObserversStopCmeTest::stop, 2) }
                    thread { actor(FindingApkObserversStopCmeTest::start, 3, 3) }
                }
                post { actor(FindingApkObserversStopCmeTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

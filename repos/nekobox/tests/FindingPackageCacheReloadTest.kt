// NekoBox PackageCache: a package-change broadcast makes reload() empty and refill uidMap while the core looks a uid
// up, so NativeInterface.packageNameByUid (NativeInterface.kt:50-63) fails with "unknown uid" for an installed app.
// Scenario: the cache is loaded; then the main thread delivers a package change (the receiver that register()
// installs, PackageCache.kt:30-33) while a core thread resolves uid 10002 (package pkg.a).
import io.nekohasekai.sagernet.ktx.packageChangeCallback
import io.nekohasekai.sagernet.utils.PackageCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackageCacheReloadTest {
    init {
        PackageCacheState.reset()
    }

    @Operation fun register() = PackageCache.register()
    @Operation fun packageChanged() = packageChangeCallback!!.invoke()
    @Operation fun packageOfUid10002(): String = PackageCacheState.packageNameByUid(10002)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingPackageCacheReloadTest::register) }
                parallel {
                    thread { actor(FindingPackageCacheReloadTest::packageChanged) }
                    thread { actor(FindingPackageCacheReloadTest::packageOfUid10002) }
                }
                post { actor(FindingPackageCacheReloadTest::packageOfUid10002) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

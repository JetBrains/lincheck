// NekoBox PackageCache: awaitLoadSync() returns before the cache is loaded when another thread is in register(),
// so the lookup that follows throws UninitializedPropertyAccessException.
// Scenario: the start-up coroutine of SagerNet.onCreate (SagerNet.kt:75-78) runs register() while a core thread asks
// NativeInterface.uidByPackageName (NativeInterface.kt:65-68) for the uid of an installed package.
import io.nekohasekai.sagernet.utils.PackageCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackageCacheEarlyReturnTest {
    init {
        PackageCacheState.reset()
    }

    @Operation fun register() = PackageCache.register()
    @Operation fun uidOfPkgA(): Int = PackageCacheState.uidByPackageName("pkg.a")

    // The data that reload() builds (lists and maps from the fake PackageManager) stays thread-local until it is
    // published, so the fake and the non-concurrent java.util collections run as atomic steps: the interleavings left
    // are those of the shared accesses (registerd, the static fields, the latch). The first version, without this and
    // with register() as thread 1, timed out under classic at 120 s (out/logs/*.run2-fresh-mutex.log).
    private fun options() = LincheckSettings {
        modelChecking {
            addGuarantee(
                forClasses { it == "android.content.pm.PackageManager" ||
                    (it.startsWith("java.util.") && !it.startsWith("java.util.concurrent")) }
                    .allMethods().treatAsAtomic()
            )
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingPackageCacheEarlyReturnTest::uidOfPkgA) }
                    thread { actor(FindingPackageCacheEarlyReturnTest::register) }
                }
                post { actor(FindingPackageCacheEarlyReturnTest::uidOfPkgA) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

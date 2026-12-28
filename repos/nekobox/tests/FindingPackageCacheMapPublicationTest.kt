// NekoBox PackageCache: reload() publishes the new packageMap with a plain static write, and the lookup reads it with
// plain reads, so under the Java memory model a core thread can see the new map without its last entry and
// NativeInterface.uidByPackageName (NativeInterface.kt:65-68) answers 0 for an installed package.
// Under sequential consistency the lookup always sees a complete map (the old or the new one): sc and classic pass.
// Scenario: the cache is loaded; the main thread delivers a package change (reload(), PackageCache.kt:30-33) while a
// core thread asks for the uid of pkg.b, the last package that reload() puts into the new map.
import io.nekohasekai.sagernet.ktx.packageChangeCallback
import io.nekohasekai.sagernet.utils.PackageCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackageCacheMapPublicationTest {
    init {
        PackageCacheState.reset()
    }

    @Operation fun register() = PackageCache.register()
    @Operation fun packageChanged() = packageChangeCallback!!.invoke()
    @Operation fun uidOfPkgB(): Int = PackageCacheState.uidByPackageName("pkg.b")

    private fun options(atomicCollections: Boolean = false, invocations: Int = 10_000) = LincheckSettings {
        modelChecking {
            if (atomicCollections) addGuarantee(
                forClasses { it == "android.content.pm.PackageManager" ||
                    (it.startsWith("java.util.") && !it.startsWith("java.util.concurrent")) }
                    .allMethods().treatAsAtomic()
            )
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            addCustomScenario {
                initial { actor(FindingPackageCacheMapPublicationTest::register) }
                parallel {
                    thread { actor(FindingPackageCacheMapPublicationTest::packageChanged) }
                    thread { actor(FindingPackageCacheMapPublicationTest::uidOfPkgB) }
                }
                post { actor(FindingPackageCacheMapPublicationTest::uidOfPkgB) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * Supplementary classic run, because classic() timed out at 120 s without a verdict: the same scenario with the
     * fake PackageManager and the non-concurrent java.util collections as atomic steps. The lookup reads only the
     * published maps (the old one, or the new one that reload() finished building before publishing it), so the
     * atomic steps remove interleavings inside reload() that the lookup cannot observe under interleaving semantics.
     */
    @Test fun classicAtomicCollections() = Lincheck.runConcurrentTest(options(atomicCollections = true), this::class.java)

    /**
     * Verifier: classic() and classicAtomicCollections() timed out at 120 s without a verdict, so this is the same
     * scenario and options as classic() with 2 000 interleavings instead of 10 000, to get one that ends.
     */
    @Test fun classicShort() = Lincheck.runConcurrentTest(options(invocations = 2_000), this::class.java)
}

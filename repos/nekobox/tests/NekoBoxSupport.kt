// Shared support of the NekoBox tests: the reset of PackageCache's static state, the two NativeInterface entry points
// that read PackageCache, and the started TrafficLooper.
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.bg.proto.TrafficLooper
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import io.nekohasekai.sagernet.ktx.packageChangeCallback
import io.nekohasekai.sagernet.utils.PackageCache
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import sun.misc.Unsafe
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/**
 * PackageCache is a Kotlin `object`, so its state is static and outlives one Lincheck invocation.
 * Every test instance (one per invocation; Lincheck builds it before the analysed execution starts) puts it back
 * into the state of a freshly started process: the four lateinit maps unset, `uidMap` empty, `registerd` false,
 * a new `loaded = Mutex(true)` (PackageCache.kt:23) and no package-change receiver.
 *
 * The latch must be a new object: relocking the static one with `tryLock()` (first version of this file, logs
 * `*.run1-static-mutex.log`) left its semaphore queue inconsistent across invocations (tool gap G2 in RESULT.md).
 * `loaded` is a `static final` field, so it is replaced through Unsafe; the PackageCache runs exclude PackageCache
 * from JIT compilation and inlining, so that no compiled code keeps an older latch as a constant.
 */
object PackageCacheState {
    private val lateinitFields =
        listOf("installedPackages", "installedPluginPackages", "installedApps", "packageMap")
            .map { PackageCache::class.java.getDeclaredField(it).apply { isAccessible = true } }

    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
    private val loadedField = PackageCache::class.java.getDeclaredField("loaded")
    private val loadedBase = unsafe.staticFieldBase(loadedField)
    private val loadedOffset = unsafe.staticFieldOffset(loadedField)

    fun reset() {
        lateinitFields.forEach { it.set(null, null) }
        PackageCache.uidMap.clear()
        PackageCache.registerd = AtomicBoolean(false)
        unsafe.putObjectVolatile(loadedBase, loadedOffset, Mutex(true))
        packageChangeCallback = null
    }

    /** The body of `NativeInterface.uidByPackageName` (moe/matsuri/nb4a/NativeInterface.kt:65-68), verbatim. */
    fun uidByPackageName(packageName: String): Int {
        PackageCache.awaitLoadSync()
        return PackageCache[packageName] ?: 0
    }

    /** The body of `NativeInterface.packageNameByUid` (moe/matsuri/nb4a/NativeInterface.kt:50-63), verbatim. */
    fun packageNameByUid(uid: Int): String {
        PackageCache.awaitLoadSync()

        if (uid <= 1000L) {
            return "android"
        }

        val packageNames = PackageCache.uidMap[uid]
        if (!packageNames.isNullOrEmpty()) for (packageName in packageNames) {
            return packageName
        }

        error("unknown uid $uid")
    }
}

/**
 * Runs a coroutine in the thread that dispatches it, and never resumes a `delay`: TrafficLooper.loop() runs its first
 * pass inside `start()` and then stays suspended in `delay(delayMs)` (TrafficLooper.kt:184) for good.
 * Implementing [Delay] keeps kotlinx.coroutines from starting its DefaultExecutor timer thread.
 */
@OptIn(InternalCoroutinesApi::class)
class ParkedLoopDispatcher : CoroutineDispatcher(), Delay {
    override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {}
}

/**
 * A TrafficLooper of a running selector group with the profiles 2, 3 and 4 (outbound tags `tag2`, `tag3`, `tag4`),
 * profile 2 selected, as ConfigBuilder builds it (ConfigBuilder.kt:463-472, 745-751): one traffic entry per tag,
 * `mainEntId` the selected profile, `selectorGroupId` the group id. `start()` runs the first pass of the loop, which
 * fills `idMap` and selects profile 2 (TrafficLooper.kt:102-132).
 */
fun startedSelectorLooper(): TrafficLooper {
    val ents = listOf(ProxyEntity(id = 2L), ProxyEntity(id = 3L), ProxyEntity(id = 4L))
    val trafficMap = LinkedHashMap<String, List<ProxyEntity>>()
    val profileTagMap = LinkedHashMap<Long, String>()
    for (ent in ents) {
        trafficMap["tag${ent.id}"] = listOf(ent)
        profileTagMap[ent.id] = "tag${ent.id}"
    }
    val config = ConfigBuildResult(
        config = "", externalIndex = emptyList(), mainEntId = 2L,
        trafficMap = trafficMap, profileTagMap = profileTagMap, selectorGroupId = 1L,
    )
    val data = BaseService.Data()
    data.proxy = ProxyInstance(config, libcore.BoxInstance())
    val looper = TrafficLooper(data, CoroutineScope(ParkedLoopDispatcher()))
    looper.start()
    check(looper.selectorNowId == 2L && looper.selectorNowFakeTag == "tag2") { "the first pass did not select profile 2" }
    return looper
}

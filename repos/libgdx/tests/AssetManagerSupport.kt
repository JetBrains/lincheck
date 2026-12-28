// libGDX 1.14.2 — shared fixture of the AssetManager tests.
// An AssetManager loads an asset in steps: update() on the main (GL) thread creates an AssetLoadingTask and submits
// it to the manager's loading thread (`executor`, one thread, AssetManager.java:77, 123); the loading thread runs
// AssetLoadingTask.call(), which asks the loader for the asset's dependencies and injects them into the manager
// (AssetLoadingTask.java:61-79, AssetManager.injectDependencies, lines 489-497); later update() calls finish the
// dependencies first and then the asset. The tests replace the manager's thread pool by a ManualAsyncExecutor, so
// that the loading thread's step is an operation of the test, and use two in-memory loaders: asset "a" depends on
// asset "b", as a BitmapFont depends on its page textures.
// The tests live in package com.badlogic.gdx.assets to reach the package-private field AssetManager.executor.
package com.badlogic.gdx.assets

import com.badlogic.gdx.assets.loaders.AsynchronousAssetLoader
import com.badlogic.gdx.assets.loaders.FileHandleResolver
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.utils.async.AsyncExecutor
import com.badlogic.gdx.utils.async.ManualAsyncExecutor
import com.badlogic.gdx.utils.Array as GdxArray

class ParentAsset
class DepAsset
class ParentParams : AssetLoaderParameters<ParentAsset>()
class DepParams : AssetLoaderParameters<DepAsset>()

/** No files: the loaders below never read one. */
object NullResolver : FileHandleResolver {
    override fun resolve(fileName: String?): FileHandle? = null
}

/** Loads a [ParentAsset] that depends on the [DepAsset] "b". */
class ParentLoader : AsynchronousAssetLoader<ParentAsset, ParentParams>(NullResolver) {
    override fun getDependencies(fileName: String?, file: FileHandle?, parameter: ParentParams?): GdxArray<AssetDescriptor<*>> {
        val deps = GdxArray<AssetDescriptor<*>>()
        deps.add(AssetDescriptor("b", DepAsset::class.java))
        return deps
    }

    override fun loadAsync(manager: AssetManager?, fileName: String?, file: FileHandle?, parameter: ParentParams?) {}

    override fun loadSync(manager: AssetManager?, fileName: String?, file: FileHandle?, parameter: ParentParams?): ParentAsset =
        ParentAsset()
}

/** Loads a [DepAsset] without dependencies. */
class DepLoader : AsynchronousAssetLoader<DepAsset, DepParams>(NullResolver) {
    override fun getDependencies(fileName: String?, file: FileHandle?, parameter: DepParams?): GdxArray<AssetDescriptor<*>>? = null

    override fun loadAsync(manager: AssetManager?, fileName: String?, file: FileHandle?, parameter: DepParams?) {}

    override fun loadSync(manager: AssetManager?, fileName: String?, file: FileHandle?, parameter: DepParams?): DepAsset =
        DepAsset()
}

/**
 * An AssetManager without default loaders whose loading thread is [executor].
 *
 * The manager creates its thread pool in its constructor into a final field (AssetManager.java:123); the field is
 * replaced through `sun.misc.Unsafe` right after construction, before the manager is used (the thread pool it
 * created has started no thread). The loaders are registered by [ensureLoaders] from the first operation, not in
 * the test constructor: Lincheck creates the test instance outside the analysed code, and the loader map is keyed by
 * `Class` objects, whose hash codes differ inside and outside the analysed code (mindustry tool gap G1).
 */
class ManagedAssets {
    val executor = ManualAsyncExecutor()
    val manager = AssetManager(NullResolver, false)
    private var loadersSet = false

    init {
        AssetManagerFixture.replaceExecutor(manager, executor)
    }

    fun ensureLoaders() {
        if (loadersSet) return
        manager.setLoader(ParentAsset::class.java, ParentLoader())
        manager.setLoader(DepAsset::class.java, DepLoader())
        loadersSet = true
    }
}

object AssetManagerFixture {
    private val unsafe: sun.misc.Unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let {
        it.isAccessible = true
        it.get(null) as sun.misc.Unsafe
    }
    private val executorOffset = unsafe.objectFieldOffset(AssetManager::class.java.getDeclaredField("executor"))

    fun replaceExecutor(manager: AssetManager, executor: AsyncExecutor) {
        unsafe.putObject(manager, executorOffset, executor)
    }
}

/** Warm-up outside the checkers (loads every class of the tested path); touched from the tests' companion objects. */
object AssetManagerWarmUp {
    init {
        // Loads "a" and its dependency "b" to the end, then unloads both.
        val m = ManagedAssets()
        m.ensureLoaders()
        m.manager.load("a", ParentAsset::class.java)
        var steps = 0
        while (!m.manager.update()) {
            m.executor.runNext()
            check(++steps < 100) { "warm-up did not finish" }
        }
        check(m.manager.isLoaded("a") && m.manager.isLoaded("b")) { "warm-up: assets not loaded" }
        m.manager.unload("a")
        check(!m.manager.isLoaded("b")) { "warm-up: dependency not unloaded" }
        m.manager.isFinished
    }
}

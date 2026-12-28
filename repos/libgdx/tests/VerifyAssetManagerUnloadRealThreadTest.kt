// libGDX 1.14.2 — verifier's check of F2 with the manager's own loading thread (no executor swap, no Lincheck).
// The real AsyncExecutor(1, "AssetManager") (AssetManager.java:123) runs AssetLoadingTask.call(). The loader's
// getDependencies (AssetLoadingTask.java:65), which real loaders spend reading the asset file, is held on a latch
// after call() has read `cancel` (line 62). Meanwhile the game thread unloads "a" and calls update(). Then the latch
// opens and call() injects the dependency "b" (line 68, AssetManager.java:489-520). A second scenario lets call()
// finish before unload() (no race) to show what does not depend on the interleaving.
package com.badlogic.gdx.assets

import com.badlogic.gdx.assets.loaders.AsynchronousAssetLoader
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.utils.GdxRuntimeException
import com.badlogic.gdx.utils.async.AsyncTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test
import com.badlogic.gdx.utils.Array as GdxArray

class VerifyAssetManagerUnloadRealThreadTest {

    /** Like ParentLoader ("a" depends on "b"), but getDependencies can be held. */
    private class GatedParentLoader(private val gated: Boolean) :
        AsynchronousAssetLoader<ParentAsset, ParentParams>(NullResolver) {
        val entered = CountDownLatch(1)
        val go = CountDownLatch(1)

        override fun getDependencies(fileName: String?, file: FileHandle?, parameter: ParentParams?): GdxArray<AssetDescriptor<*>> {
            if (gated) {
                entered.countDown()
                check(go.await(10, TimeUnit.SECONDS)) { "latch not opened" }
            }
            val deps = GdxArray<AssetDescriptor<*>>()
            deps.add(AssetDescriptor("b", DepAsset::class.java))
            return deps
        }

        override fun loadAsync(manager: AssetManager?, fileName: String?, file: FileHandle?, parameter: ParentParams?) {}

        override fun loadSync(manager: AssetManager?, fileName: String?, file: FileHandle?, parameter: ParentParams?): ParentAsset =
            ParentAsset()
    }

    /** The pool has one thread and runs tasks in order: when this no-op task is done, every earlier task is done. */
    private fun awaitLoadingThread(manager: AssetManager) {
        manager.executor.submit(AsyncTask<Void?> { null }).get()
    }

    private class Outcome(val updateAfterUnload: Boolean, val finishedAfterInjection: Boolean, val aLoaded: Boolean,
                          val bLoaded: Boolean, val line: String)

    private fun scenario(race: Boolean): Outcome {
        val loader = GatedParentLoader(race)
        val manager = AssetManager(NullResolver, false)
        manager.setLoader(ParentAsset::class.java, loader)
        manager.setLoader(DepAsset::class.java, DepLoader())
        manager.load("a", ParentAsset::class.java)
        check(!manager.update()) { "first update() finished" } // submits the task of "a" to the loading thread
        if (race) check(loader.entered.await(10, TimeUnit.SECONDS)) { "loading thread did not start" }
        else awaitLoadingThread(manager)
        manager.unload("a")
        val updateAfterUnload = manager.update()
        loader.go.countDown()
        awaitLoadingThread(manager)
        val finishedAfterInjection = manager.isFinished
        val queuedAfterInjection = manager.queuedAssets
        var updates = 0
        while (!manager.update()) { // the render loop keeps calling update()
            check(++updates < 1_000_000) { "update() never finished" }
            Thread.yield()
        }
        val aLoaded = manager.isLoaded("a")
        val bLoaded = manager.isLoaded("b")
        val loadedAssets = manager.loadedAssets
        val unloadAgain = try {
            manager.unload("a"); "returned"
        } catch (e: GdxRuntimeException) {
            "threw \"${e.message}\""
        }
        manager.dispose()
        val line = "race=$race: update() after unload(\"a\") = $updateAfterUnload; then the loading thread finished: " +
            "isFinished() = $finishedAfterInjection, queued = $queuedAfterInjection; after update() until true: " +
            "isLoaded(\"a\") = $aLoaded, isLoaded(\"b\") = $bLoaded, loadedAssets = $loadedAssets; unload(\"a\") again $unloadAgain"
        return Outcome(updateAfterUnload, finishedAfterInjection, aLoaded, bLoaded, line)
    }

    @Test
    fun plain() {
        val race = scenario(race = true)
        val noRace = scenario(race = false)
        println("VerifyAssetManagerUnloadRealThreadTest.plain")
        println("  " + race.line)
        println("  " + noRace.line)
        check(!(race.updateAfterUnload && !race.finishedAfterInjection) && !(race.bLoaded && !race.aLoaded)) {
            "update() returned true after unload(\"a\"), then the loading thread queued \"b\" (isFinished() = " +
                "${race.finishedAfterInjection}) and \"b\" was loaded although \"a\" is not (isLoaded(\"b\") = ${race.bLoaded})"
        }
    }
}
